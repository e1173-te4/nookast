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
        phone.progress(1, 1_200, ProgressCause.SEEK) // "finish listening from 20:00"

        phone.sync()

        assertEquals(1_200, server.episode(1)!!.listenSeconds)
        assertFalse(server.episode(1)!!.completed)
        assertEquals(1_200L, phone.resumeSeconds(1))
        assertEquals("a move credits no listening time", 0, server.episode(1)!!.creditedSeconds)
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
        server.failNext(UNCOMPLETED, Fault.LoseResponse)

        phone.syncRepeatedly(2)

        assertEquals(1_200, server.episode(1)!!.listenSeconds)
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
        phone.listen(1, 1_870, 1_875)
        phone.sync()
        phone.progress(1, 1_200, ProgressCause.SEEK)
        phone.playing = false
        server.failNext(RECORD, Fault.Status(503))
        phone.sync() // the server is at 0 now, the position itself did not get through
        assertEquals(0, server.episode(1)!!.listenSeconds)
        car.open(1)
        car.listen(1, 5, 2_500)
        car.sync()

        phone.syncRepeatedly(2)

        assertEquals(2_500, server.episode(1)!!.listenSeconds)
        assertEquals(2_500L, phone.resumeSeconds(1))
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
