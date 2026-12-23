package ru.e1173.nookast.sync

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ru.e1173.nookast.core.sync.PinePodsSyncApi
import ru.e1173.nookast.core.sync.ProgressIntent
import ru.e1173.nookast.core.sync.SyncCallException
import ru.e1173.nookast.core.sync.SyncFailure
import ru.e1173.nookast.testing.FakePinePodsServer
import ru.e1173.nookast.testing.FakePinePodsServer.Fault
import ru.e1173.nookast.testing.SyncDevice

/**
 * Positions on PinePods 0.9.3 (aea1609), where `record_listen_duration` no longer only grows and
 * skips a repeated report (BL-068, BL-062). Both devices of a user share one API key, as on the
 * real server, so the server cannot tell the phone from the car.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Server093ScenariosTest {
    private lateinit var server: FakePinePodsServer
    private val devices = mutableListOf<SyncDevice>()

    @Before
    fun setUp() {
        server = FakePinePodsServer().start()
        server.version = "0.9.3"
        server.queue091 = true
        (1..5).forEach { server.addEpisode(it) }
    }

    @After
    fun tearDown() {
        devices.forEach(SyncDevice::close)
        server.close()
    }

    private fun device(name: String) =
        SyncDevice(RuntimeEnvironment.getApplication(), server, name).also { devices += it }

    /** The phone played to 1800 with a network and to 1900 without; the car then went on to 3000. */
    private suspend fun phoneBehindTheCar(): SyncDevice {
        val phone = device("phone")
        val car = device("car")
        phone.listen(1, 1_795, 1_800)
        phone.sync()
        phone.listen(1, 1_805, 1_900)
        car.open(1)
        car.listen(1, 1_805, 2_990)
        car.sync()
        car.listen(1, 2_995, 3_000)
        car.sync()
        assertEquals(3_000, server.episode(1)!!.listenSeconds)
        return phone
    }

    // --- An old position must not undo a newer one (BL-068) ---

    /** The phone's last report got through, then the car went on to 3000; the phone knows nothing of it. */
    private suspend fun trustedPhoneBehindTheCar(): SyncDevice {
        val phone = device("phone")
        val car = device("car")
        phone.listen(1, 1_795, 1_800)
        phone.sync()
        car.open(1)
        car.listen(1, 1_805, 3_000)
        car.sync()
        assertEquals(3_000, server.episode(1)!!.listenSeconds)
        return phone
    }

    @Test
    fun ticksAfterAConflictingRewindDoNotRollTheCarBack() = runBlocking {
        val phone = trustedPhoneBehindTheCar()
        phone.progress(1, 1_200, ProgressCause.SEEK)
        phone.sync() // the conflict: the car is ahead
        assertEquals(3_000, server.episode(1)!!.listenSeconds)

        phone.progress(1, 1_205, ProgressCause.PERIODIC)
        phone.sync()

        assertEquals(3_000, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun aPauseThatSentNothingStillEndsTheTrust() = runBlocking {
        val phone = trustedPhoneBehindTheCar()
        phone.playing = false // at the position already sent: there is nothing to deliver
        phone.sync()
        phone.playing = true
        phone.progress(1, 1_805, ProgressCause.PERIODIC)

        phone.sync()

        assertEquals(3_000, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun aForwardSeekOnPauseWinsOverAnEarlierRewindElsewhere() = runBlocking {
        val phone = device("phone")
        val car = device("car")
        phone.listen(1, 1_995, 2_000)
        phone.sync()
        phone.playing = false
        car.open(1)
        car.progress(1, 600, ProgressCause.SEEK)
        car.sync()
        assertEquals(600, server.episode(1)!!.listenSeconds)

        phone.progress(1, 2_500, ProgressCause.SEEK)
        phone.sync()

        assertEquals(2_500, server.episode(1)!!.listenSeconds)
        assertEquals(2_500L, phone.resumeSeconds(1))
    }

    @Test
    fun phonePausedWithoutNetworkDoesNotRollTheCarBack() = runBlocking {
        val phone = phoneBehindTheCar()
        phone.playing = false // the pause keeps the session

        phone.sync()

        assertEquals(3_000, server.episode(1)!!.listenSeconds)
        assertEquals(3_000L, phone.resumeSeconds(1))
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun phoneResumedBeforeTheNetworkIsBackDoesNotRollTheCarBack() = runBlocking {
        val phone = phoneBehindTheCar()
        phone.activeSession = "phone-session-2" // Play after a long pause, still without a network
        phone.listen(1, 1_905, 1_950)

        phone.sync()

        assertEquals(3_000, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun playbackThatLostTheNetworkChecksTheServerOnReturn() = runBlocking {
        val phone = phoneBehindTheCar()
        // The same session never stopped sounding; the outage alone makes it unsure.
        server.offline = true
        phone.sync()
        server.offline = false

        phone.syncRepeatedly(2)

        assertEquals(3_000, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun steadyPlaybackSendsWithoutReadingTheServerEachTime() = runBlocking {
        val phone = device("phone")
        phone.listen(1, 5, 10)
        phone.sync()
        val reads = server.callsTo(METADATA).size

        phone.listen(1, 15, 20)
        phone.sync()
        phone.listen(1, 25, 30)
        phone.sync()

        assertEquals(30, server.episode(1)!!.listenSeconds)
        assertEquals(reads, server.callsTo(METADATA).size)
    }

    @Test
    fun pausedPhoneStillDeliversItsLastSeconds() = runBlocking {
        val phone = device("phone")
        phone.listen(1, 5, 1_000)
        phone.sync()
        phone.listen(1, 1_005, 1_012)
        phone.playing = false

        phone.sync()

        assertEquals(1_010, server.episode(1)!!.listenSeconds)
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun pausedPhoneAcceptsARewindMadeElsewhere() = runBlocking {
        val phone = device("phone")
        val car = device("car")
        phone.listen(1, 1_995, 2_000)
        phone.sync()
        phone.listen(1, 2_005, 2_010)
        phone.playing = false
        phone.wait(60)
        car.open(1)
        car.progress(1, 600, ProgressCause.SEEK)
        car.sync()

        phone.sync()

        assertEquals(600, server.episode(1)!!.listenSeconds)
        assertEquals(600L, phone.resumeSeconds(1))
    }

    // --- The user's own move back keeps working ---

    @Test
    fun rewindAndPauseReachTheServer() = runBlocking {
        val phone = device("phone")
        phone.listen(1, 1_870, 1_875)
        phone.sync()
        phone.progress(1, 1_200, ProgressCause.SEEK)
        phone.playing = false

        phone.sync()

        assertEquals(1_200, server.episode(1)!!.listenSeconds)
        assertEquals(1_200L, phone.resumeSeconds(1))
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun markedUnplayedReturnsToTheBeginning() = runBlocking {
        val phone = device("phone")
        phone.complete(1)
        phone.sync()
        phone.playing = false
        phone.progress(1, 0, ProgressCause.UNCOMPLETE)

        phone.sync()

        assertEquals(0, server.episode(1)!!.listenSeconds)
        assertFalse(server.episode(1)!!.completed)
        assertEquals(0, phone.pendingCount())
    }

    // --- A move back must not stay at 0 (BL-062) ---

    @Test
    fun replayFromExactlyTheLastReportDoesNotStayAtZero() = runBlocking {
        val phone = device("phone")
        phone.listen(1, 1_195, 1_200)
        phone.sync() // the key's last report is 1200
        phone.complete(1)
        phone.sync()
        val credited = server.episode(1)!!.creditedSeconds
        phone.progress(1, 1_200, ProgressCause.SEEK) // "finish listening from 20:00"

        phone.sync()

        assertEquals(1_200, server.episode(1)!!.listenSeconds)
        assertFalse(server.episode(1)!!.completed)
        assertEquals(1_200L, phone.resumeSeconds(1))
        assertEquals("a move credits no listening time", credited, server.episode(1)!!.creditedSeconds)
    }

    @Test
    fun rewindIsFinishedAfterADatabaseFailureOnTheServer() = runBlocking {
        val phone = device("phone")
        phone.listen(1, 1_870, 1_875)
        phone.sync()
        phone.progress(1, 1_200, ProgressCause.SEEK)
        server.failProgressWrites = 1

        phone.syncRepeatedly(2)

        assertEquals(1_200, server.episode(1)!!.listenSeconds)
        assertEquals(1_200L, phone.resumeSeconds(1))
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun rewindIsFinishedWhenTheResetAnswerWasLost() = runBlocking {
        val phone = device("phone")
        phone.listen(1, 1_195, 1_200)
        phone.sync()
        phone.complete(1)
        phone.sync()
        phone.progress(1, 1_200, ProgressCause.SEEK)
        phone.wait(5) // the reset is dated later than the choice
        syncLosingResetAnswer(phone)

        phone.syncRepeatedly(2)

        assertEquals(1_200, server.episode(1)!!.listenSeconds)
        assertEquals(1_200L, phone.resumeSeconds(1))
    }

    @Test
    fun aLostResetAnswerSurvivesARestartAndAnotherFailure() = runBlocking {
        val phone = device("phone")
        phone.complete(1)
        phone.sync()
        phone.wait(5)
        phone.progress(1, 1_200, ProgressCause.SEEK)
        phone.wait(5)
        syncLosingResetAnswer(phone)
        phone.restartEngine()
        server.failNext(PROGRESS, Fault.Status(503))

        phone.syncRepeatedly(3)

        assertEquals(1_200, server.episode(1)!!.listenSeconds)
        assertEquals(1_200L, phone.resumeSeconds(1))
    }

    /** One pass whose reset is done by the server, but no answer to it comes, however often the HTTP client tries. */
    private suspend fun syncLosingResetAnswer(phone: SyncDevice) {
        server.failNext(UNCOMPLETED, *Array(20) { Fault.LoseResponse })
        val report = phone.sync()
        server.clearFaults()
        assertTrue("the pass must fail", report.failures.isNotEmpty())
        assertEquals(0, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun aLostResetAnswerSurvivesTheQueueReadOfTheSamePass() = runBlocking {
        val phone = device("phone")
        phone.complete(1)
        phone.sync()
        server.webQueue(1)
        phone.wait(5)
        phone.progress(1, 1_200, ProgressCause.SEEK)
        phone.wait(5)
        syncLosingResetAnswer(phone)

        phone.syncRepeatedly(3)

        assertEquals(1_200, server.episode(1)!!.listenSeconds)
        assertEquals(1_200L, phone.resumeSeconds(1))
    }

    @Test
    fun aSeekWhileTheResetTravelsIsNotLost() = runBlocking {
        val phone = device("phone")
        phone.play(1, 1_990, 2_000) // 300 is below what was sent, so the rewind starts over
        phone.sync()
        phone.complete(1)
        phone.sync()
        phone.wait(5)
        phone.progress(1, 1_200, ProgressCause.SEEK)
        server.beforeNext[UNCOMPLETED] = {
            runBlocking {
                phone.wait(2)
                phone.progress(1, 300, ProgressCause.SEEK)
                phone.wait(8)
            }
        }
        server.webQueue(1)
        server.failNext(PROGRESS, Fault.Status(503))

        phone.syncRepeatedly(3)

        assertEquals(300, server.episode(1)!!.listenSeconds)
        assertEquals(300L, phone.resumeSeconds(1))
    }

    @Test
    fun aResetMadeElsewhereLaterBeatsAnOlderChoice() = runBlocking {
        val phone = device("phone")
        phone.complete(1)
        phone.sync()
        phone.progress(1, 1_200, ProgressCause.SEEK) // no network
        phone.playing = false
        phone.wait(3_600)
        server.webMarkUncompleted(1)

        phone.syncRepeatedly(2)

        assertEquals(0, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun ourPlaceFarBeyondTheBaseIsNotAConflict() = runBlocking {
        for (restart in listOf(false, true)) {
            val id = if (restart) 2 else 1
            val phone = device("phone$id")
            phone.play(id, 990, 1_000)
            phone.sync()
            phone.wait(30)
            phone.progress(id, 1_030, ProgressCause.PERIODIC)
            server.failNext(PROGRESS, Fault.LoseResponse)
            phone.sync()
            assertEquals(1_030, server.episode(id)!!.listenSeconds)
            phone.wait(5)
            phone.progress(id, 200, ProgressCause.SEEK)
            if (restart) phone.restartEngine()

            phone.syncRepeatedly(2)

            assertEquals("restart $restart", 200, server.episode(id)!!.listenSeconds)
            assertEquals("restart $restart", 200L, phone.resumeSeconds(id))
        }
    }

    /** The phone's report of 3000 travelled for 10 s, and the user moved back to 200 meanwhile. */
    private suspend fun rewoundWhileTheReportTravelled(phone: SyncDevice, answer: Fault?) {
        phone.play(1, 2_960, 2_970)
        phone.sync()
        phone.wait(30)
        phone.progress(1, 3_000, ProgressCause.PERIODIC)
        server.beforeNext[PROGRESS] = {
            runBlocking {
                phone.wait(2)
                phone.progress(1, 200, ProgressCause.SEEK)
                phone.wait(8)
            }
        }
        answer?.let { server.failNext(PROGRESS, it) }
        phone.sync()
        assertEquals(3_000, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun ourLateReportWithALostAnswerDoesNotBeatOurRewind() = runBlocking {
        val phone = device("phone")
        rewoundWhileTheReportTravelled(phone, Fault.LoseResponse)

        phone.syncRepeatedly(2)

        assertEquals(200, server.episode(1)!!.listenSeconds)
        assertEquals(200L, phone.resumeSeconds(1))
    }

    @Test
    fun failedRetriesDoNotPushOutTheOwnPlace() = runBlocking {
        val phone = device("phone")
        rewoundWhileTheReportTravelled(phone, Fault.LoseResponse)
        phone.playing = false
        server.failNext(PROGRESS, Fault.Status(503), Fault.Status(503), Fault.Status(503), Fault.Status(503))

        phone.syncRepeatedly(6)

        assertEquals(200, server.episode(1)!!.listenSeconds)
        assertEquals(200L, phone.resumeSeconds(1))
    }

    @Test
    fun aFailedSecondTryStillKnowsTheOwnPlace() = runBlocking {
        val phone = device("phone")
        rewoundWhileTheReportTravelled(phone, answer = null)
        // The rewind loses to our own place, and the second try right after it fails.
        server.beforeNext[PROGRESS] = { server.failSecondProgress = true }

        phone.syncRepeatedly(3)

        assertEquals(200, server.episode(1)!!.listenSeconds)
        assertEquals(200L, phone.resumeSeconds(1))
    }

    @Test
    fun anIntentOlderThanOurOwnPlaceDoesNotReplaceIt() = runBlocking {
        val phone = device("phone")
        val before = phone.wallMs
        phone.wait(600)
        phone.play(1, 1_990, 2_000)
        phone.sync()
        // Waited elsewhere (RSS-only, §11) since before the playback.
        phone.repository.recordProgress(1, ProgressIntent.Rewind(300_000, 3_600_000, "old"), madeAtEpochMs = before)

        phone.sync()

        assertEquals(2_000, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun unplayedElsewhereIsNotTakenForOurOwnReset() = runBlocking {
        val phone = device("phone")
        phone.complete(1)
        phone.sync()
        phone.progress(1, 0, ProgressCause.UNCOMPLETE)
        phone.sync()
        phone.play(1, 5, 600) // no network
        phone.playing = false
        phone.wait(60)
        server.webMarkUncompleted(1)

        phone.sync()

        assertEquals(0, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun aResumedRewindYieldsToANewerPlaceBehindIt() = runBlocking {
        val phone = device("phone")
        phone.complete(1)
        phone.sync()
        phone.progress(1, 1_200, ProgressCause.SEEK)
        phone.playing = false
        server.failNext(PROGRESS, Fault.Status(503))
        phone.sync()
        phone.wait(60)
        server.webSetNewest(1, 600)

        phone.syncRepeatedly(2)

        assertEquals(600, server.episode(1)!!.listenSeconds)
        assertEquals(600L, phone.resumeSeconds(1))
    }

    @Test
    fun pausedPositionIsDeliveredAfterADatabaseFailureOnTheServer() = runBlocking {
        val phone = device("phone")
        phone.listen(1, 995, 1_000)
        phone.sync()
        phone.listen(1, 1_005, 1_010)
        phone.playing = false
        server.failProgressWrites = 1

        phone.syncRepeatedly(2)

        assertEquals(1_010, server.episode(1)!!.listenSeconds)
        assertEquals(1_010L, phone.resumeSeconds(1))
    }

    @Test
    fun aLateRewindDoesNotUndoWhatTheCarPlayedSince() = runBlocking {
        val phone = device("phone")
        val car = device("car")
        phone.complete(1) // only a completed episode needs the reset to 0
        phone.sync()
        phone.progress(1, 1_200, ProgressCause.SEEK)
        phone.playing = false
        server.failNext(PROGRESS, Fault.Status(503))
        phone.sync() // the server is at 0 now, the position itself did not get through
        assertEquals(0, server.episode(1)!!.listenSeconds)
        car.open(1)
        car.listen(1, 5, 2_500)
        car.sync()

        phone.syncRepeatedly(2)

        assertEquals(2_500, server.episode(1)!!.listenSeconds)
        assertEquals(2_500L, phone.resumeSeconds(1))
    }

    // --- The newest observation wins, whoever delivers it first (BL-064) ---

    @Test
    fun aPlaceTheCarStoredBetweenOurReadAndOurWriteStays() = runBlocking {
        val phone = device("phone")
        phone.play(1, 1_990, 2_000)
        phone.sync()
        phone.play(1, 2_005, 2_010)
        phone.playing = false
        phone.wait(600)
        // The control read still shows 2000; the car's rewind lands right before our write.
        server.beforeNext[PROGRESS] = { server.webSetNewest(1, 600) }

        phone.sync()

        assertEquals(600, server.episode(1)!!.listenSeconds)
        assertEquals(600L, phone.resumeSeconds(1))
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun twoDevicesPlayingAtOnceKeepTheLatestObservation() = runBlocking {
        val phone = device("phone")
        val car = device("car")
        phone.play(1, 995, 1_000)
        phone.sync()
        car.play(1, 2_995, 3_000)
        car.sync()
        phone.wait(5)
        phone.progress(1, 1_005, ProgressCause.PERIODIC) // made first, delivered last
        phone.wait(20)
        car.progress(1, 3_005, ProgressCause.PERIODIC)
        car.sync()
        assertEquals(3_005, server.episode(1)!!.listenSeconds)

        phone.sync()

        assertEquals(3_005, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun aRewindElsewhereAfterOurForwardSeekWithoutNetworkWins() = runBlocking {
        val phone = device("phone")
        val car = device("car")
        phone.play(1, 1_990, 2_000)
        phone.sync()
        phone.playing = false
        phone.progress(1, 2_500, ProgressCause.SEEK) // no network
        phone.wait(600)
        car.open(1)
        car.progress(1, 600, ProgressCause.SEEK)
        car.sync()

        phone.sync()

        assertEquals(600, server.episode(1)!!.listenSeconds)
        assertEquals(600L, phone.resumeSeconds(1))
    }

    @Test
    fun ourForwardSeekAfterARewindElsewhereWinsEvenWithTheSessionClosed() = runBlocking {
        val phone = device("phone")
        val car = device("car")
        phone.play(1, 1_990, 2_000)
        phone.sync()
        phone.playing = false
        car.open(1)
        car.progress(1, 600, ProgressCause.SEEK)
        car.sync()
        phone.wait(600)
        phone.progress(1, 2_500, ProgressCause.SEEK) // no network, knows nothing of the car
        phone.activeSession = null // the service stopped
        phone.wait(60)

        phone.sync()

        assertEquals(2_500, server.episode(1)!!.listenSeconds)
        assertEquals(2_500L, phone.resumeSeconds(1))
    }

    @Test
    fun aRewindIsOneRequestAndNeverPutsTheServerAtZero() = runBlocking {
        val phone = device("phone")
        phone.play(1, 1_870, 1_875)
        phone.sync()
        phone.wait(5)
        phone.progress(1, 1_200, ProgressCause.SEEK)

        phone.sync()

        assertEquals(1_200, server.episode(1)!!.listenSeconds)
        assertTrue(server.callsTo(UNCOMPLETED).isEmpty())
        assertTrue("0.9.3 is told the time, not asked to guess", server.callsTo(RECORD).isEmpty())
    }

    @Test
    fun aRewindOlderThanTheOtherDevicesPlaceDoesNotWin() = runBlocking {
        val phone = device("phone")
        phone.play(1, 1_870, 1_875)
        phone.sync()
        phone.progress(1, 1_200, ProgressCause.SEEK)
        phone.wait(600)
        server.beforeNext[PROGRESS] = { server.webSetNewest(1, 900) }

        phone.sync()

        assertEquals(900, server.episode(1)!!.listenSeconds)
        assertEquals(900L, phone.resumeSeconds(1))
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun aChangedDateOnThePhoneDoesNotChangeTheAgeOfItsPlace() = runBlocking {
        val phone = device("phone")
        val car = device("car")
        phone.play(1, 1_990, 2_000)
        phone.sync()
        phone.playing = false
        phone.progress(1, 2_500, ProgressCause.SEEK)
        phone.wait(600)
        car.open(1)
        car.progress(1, 600, ProgressCause.SEEK)
        car.sync()
        phone.wallMs -= 24 * 3_600_000L // by the date alone the seek would now be from the future

        phone.sync()

        assertEquals(600, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun aPlaceKeepsItsAgeOverARestartOfThePhone() = runBlocking {
        val phone = device("phone")
        val car = device("car")
        phone.play(1, 1_990, 2_000)
        phone.sync()
        phone.playing = false
        phone.progress(1, 2_500, ProgressCause.SEEK)
        phone.wait(600)
        car.open(1)
        car.progress(1, 600, ProgressCause.SEEK)
        car.sync()
        phone.reboot()
        phone.wait(60)

        phone.sync()

        assertEquals(600, server.episode(1)!!.listenSeconds)
        assertEquals(600L, phone.resumeSeconds(1))
    }

    @Test
    fun readingTheServerDoesNotMakeAWaitingPlaceYounger() = runBlocking {
        val phone = device("phone")
        val car = device("car")
        phone.play(1, 1_990, 2_000)
        phone.sync()
        phone.playing = false
        phone.progress(1, 2_500, ProgressCause.SEEK)
        phone.wait(300)
        phone.open(1) // a control read of the same episode
        phone.wait(300)
        car.open(1)
        car.progress(1, 600, ProgressCause.SEEK)
        car.sync()

        phone.sync()

        assertEquals(600, server.episode(1)!!.listenSeconds)
    }

    @Test
    fun ourOwnLateReportDoesNotBeatOurNextOne() = runBlocking {
        val phone = device("phone")
        phone.play(1, 995, 1_000)
        phone.elapsedMs += 900 // the report travels: the server dates it later than it was made
        phone.sync()
        phone.playing = false
        server.beforeNext[PROGRESS] = { server.timeMs += 1_500 }
        phone.progress(1, 1_001, ProgressCause.PAUSE)
        phone.elapsedMs += 1_200

        phone.sync()
        phone.syncRepeatedly(2)

        assertEquals(1_001, server.episode(1)!!.listenSeconds)
        assertEquals(1_001L, phone.resumeSeconds(1))
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun aDeletedEpisodeIsNamedByTheTimedReportToo() = runBlocking {
        val phone = device("phone")
        phone.play(1, 5, 10)
        phone.sync()
        phone.play(1, 15, 20)
        server.deleteEpisode(1)

        val report = phone.sync()

        assertEquals(mapOf("progress:1" to SyncFailure.PERMANENT), report.failures)
        phone.syncRepeatedly(3)
        assertEquals(1, phone.repository.deadLetterCount())
    }

    @Test
    fun aPlaceFromBeforeTheUpdateGoesTheOldWay() = runBlocking {
        val phone = device("phone")
        phone.play(1, 995, 1_000)
        phone.sync()
        phone.play(1, 1_005, 1_010)
        phone.database.openHelper.writableDatabase.execSQL(
            "UPDATE playback_progress SET observed_at_epoch_ms = NULL, observed_elapsed_ms = NULL, observed_boot = NULL",
        )
        val timed = server.callsTo(PROGRESS).size

        phone.sync()

        assertEquals(1_010, server.episode(1)!!.listenSeconds)
        assertEquals("a time is never made up", timed, server.callsTo(PROGRESS).size)
    }

    // --- Listened time is counted once (the condition of BL-061) ---

    @Test
    fun playedTimeIsCreditedOnce() = runBlocking {
        val phone = device("phone")
        phone.play(1, 0, 60)
        phone.sync()
        phone.play(1, 65, 120)
        phone.sync()

        // The 5 s between 60 and 65 went by without a tick of the clock.
        assertEquals(60 + 55, server.episode(1)!!.creditedSeconds)
    }

    @Test
    fun aLostAnswerDoesNotCreditTheTimeTwice() = runBlocking {
        val phone = device("phone")
        phone.play(1, 0, 60)
        server.failNext(PROGRESS, Fault.LoseResponse)

        phone.syncRepeatedly(3)

        assertEquals(60, server.episode(1)!!.listenSeconds)
        assertEquals(60, server.episode(1)!!.creditedSeconds)
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun aRefusedReportKeepsItsTimeForTheNextOne() = runBlocking {
        val phone = device("phone")
        phone.play(1, 0, 60)
        server.failNext(PROGRESS, Fault.Status(429))

        phone.syncRepeatedly(3)

        assertEquals(60, server.episode(1)!!.creditedSeconds)
    }

    @Test
    fun timePlayedWithoutNetworkIsCreditedAfterARestart() = runBlocking {
        val phone = device("phone")
        phone.play(1, 0, 60)
        phone.sync()
        server.offline = true
        phone.play(1, 65, 600)
        phone.sync()
        phone.restartEngine()
        server.offline = false

        phone.syncRepeatedly(2)

        assertEquals(600, server.episode(1)!!.listenSeconds)
        assertEquals(60 + 535, server.episode(1)!!.creditedSeconds)
    }

    @Test
    fun aSeekCreditsNoTimeAndFastPlaybackCreditsTheRealTime() = runBlocking {
        val phone = device("phone")
        phone.play(1, 0, 60)
        phone.wait(1)
        phone.progress(1, 1_000, ProgressCause.SEEK)
        phone.wait(5)
        phone.progress(1, 1_010, ProgressCause.PERIODIC) // at 2x
        phone.sync()

        // The seek itself is an intent of the player's session: no more than the second around it.
        assertEquals(66, server.episode(1)!!.creditedSeconds)
    }

    @Test
    fun timeOfAFinishedEpisodeIsCreditedToo() = runBlocking {
        val phone = device("phone")
        phone.play(1, 3_540, 3_595)
        phone.wait(5)
        phone.complete(1)

        phone.sync()

        assertTrue(server.episode(1)!!.completed)
        assertEquals(60, server.episode(1)!!.creditedSeconds)
    }

    @Test
    fun aPauseIsNotListening() = runBlocking {
        val phone = device("phone")
        phone.play(1, 0, 60)
        phone.playing = false
        phone.progress(1, 60, ProgressCause.PAUSE)
        phone.wait(40 * 60)
        phone.complete(1) // «Played» on a pause that is still open
        phone.sync()
        assertEquals(60, server.episode(1)!!.creditedSeconds)

        phone.playing = true
        phone.play(2, 0, 60)
        phone.playing = false
        phone.progress(2, 60, ProgressCause.PAUSE)
        phone.wait(50)
        phone.playing = true
        phone.progress(2, 1_000, ProgressCause.SEEK)
        phone.sync()
        assertEquals(60, server.episode(2)!!.creditedSeconds)
    }

    @Test
    fun aFailureToCreditDoesNotFailTheCompletion() = runBlocking {
        val phone = device("phone")
        phone.play(1, 3_540, 3_595)
        phone.wait(5)
        phone.complete(1)
        server.failNext(PROGRESS, Fault.Status(503))

        val report = phone.sync()

        assertTrue(report.failures.isEmpty())
        assertTrue(server.episode(1)!!.completed)
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun aServerThatLostTheRouteStillTakesThePlace() = runBlocking {
        val phone = device("phone")
        phone.play(1, 0, 60)
        phone.sync()
        server.failNext(PROGRESS, Fault.Status(404, """{"detail":"Not found"}""", "application/json"))
        phone.play(1, 65, 120)

        phone.sync()

        assertEquals(120, server.episode(1)!!.listenSeconds)
        assertEquals(0, phone.pendingCount())
    }

    // --- PinePods 0.9.2 keeps its calls ---

    @Test
    fun theOldServerIsNeverAskedForTheNewEndpoint() = runBlocking {
        server.version = "0.9.2"
        val phone = phoneBehindTheCar()
        phone.playing = false
        phone.sync()
        assertEquals(3_000, server.episode(1)!!.listenSeconds)
        assertEquals(3_000L, phone.resumeSeconds(1))

        phone.progress(1, 1_200, ProgressCause.SEEK)
        phone.sync()

        assertEquals(1_200, server.episode(1)!!.listenSeconds)
        assertEquals(1_200L, phone.resumeSeconds(1))
        assertTrue(server.callsTo(PROGRESS).isEmpty())
    }

    @Test
    fun setPositionIsQuietOnAnOldServerAndNamesADeletedEpisode() {
        val api = PinePodsSyncApi()
        server.version = "0.9.2"
        api.setPosition(server.session(), 1, 100)
        assertEquals(0, server.episode(1)!!.listenSeconds ?: 0)

        server.version = "0.9.3"
        val error = assertThrows(SyncCallException::class.java) { api.setPosition(server.session(), 99, 100) }
        assertEquals(SyncFailure.PERMANENT, error.failure)
    }

    private companion object {
        const val RECORD = "/api/data/record_listen_duration"
        const val METADATA = "/api/data/get_episode_metadata"
        const val UNCOMPLETED = "/api/data/mark_episode_uncompleted"
        const val PROGRESS = "/api/data/progress"
    }
}
