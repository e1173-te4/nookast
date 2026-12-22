package ru.e1173.nookast.sync

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ru.e1173.nookast.testing.FakePinePodsServer
import ru.e1173.nookast.testing.FakePinePodsServer.Fault
import ru.e1173.nookast.testing.SyncDevice

/**
 * Server changes of PinePods 0.9.1/0.9.2 (tag 0.9.2, caed396) that touch synchronization:
 * where `queue_pod` puts an episode, completion leaving the queue, and merged episode ids
 * (FINDINGS V-01, V-02).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Server092ScenariosTest {
    private lateinit var server: FakePinePodsServer
    private val devices = mutableListOf<SyncDevice>()

    @Before
    fun setUp() {
        server = FakePinePodsServer().start()
        server.version = "0.9.2"
        server.queue091 = true
        (1..9).forEach { server.addEpisode(it) }
        server.addEpisode(40)
    }

    @After
    fun tearDown() {
        devices.forEach(SyncDevice::close)
        server.close()
    }

    private fun device(name: String) =
        SyncDevice(RuntimeEnvironment.getApplication(), server, name).also { devices += it }

    /** Web adds on 0.9.1+ go to the top, so the queue below reads 3, 2, 1. */
    private fun webQueue(vararg ids: Int) = ids.forEach(server::webQueue)

    // --- Queue position (item 1) ---

    @Test
    fun addAtTheEndStaysAtTheEndAlthoughTheServerPutsItOnTop() = runBlocking {
        val phone = device("phone")
        webQueue(1, 2, 3)
        phone.sync()
        assertEquals(listOf(3, 2, 1), phone.localQueue())

        phone.add(9)
        phone.sync()

        assertEquals(listOf(3, 2, 1, 9), server.queueIds())
        assertEquals(listOf(3, 2, 1, 9), phone.localQueue())
    }

    @Test
    fun addUnderAnotherDevicesEpisodeKeepsNookastsPlace() = runBlocking {
        val phone = device("phone")
        webQueue(1, 2, 3)
        server.nowPlayingElsewhere = 2
        phone.sync()

        phone.add(9, index = 3)
        phone.sync()

        assertEquals(listOf(3, 2, 1, 9), server.queueIds())
    }

    @Test
    fun episodeFinishedElsewhereIsNotBroughtBackByTheFullOrder() = runBlocking {
        val phone = device("phone")
        webQueue(1, 2, 3)
        phone.sync()
        phone.move(1, 0) // offline drag: 1, 3, 2
        server.webMarkCompleted(1) // another device finishes it: 0.9.1+ removes it from the queue
        phone.add(5)

        phone.sync()

        assertEquals(listOf(3, 2, 5), server.queueIds())
        assertFalse(1 in phone.localQueue())
        val reorder = server.callsTo(REORDER).last().body!!
        val sent = reorder.getJSONArray("episode_ids").let { ids -> (0 until ids.length()).map(ids::getInt) }
        assertFalse(1 in sent)
        assertTrue(reorder.has("episodes"))
    }

    @Test
    fun episodeStartedOnTopElsewhereKeepsItsPlace() = runBlocking {
        val phone = device("phone")
        webQueue(1, 2, 3) // 3, 2, 1
        phone.sync()
        server.webReorder(listOf(1, 3, 2)) // web/mobile `queue_bump`: the started episode goes first
        phone.add(9)

        phone.sync()

        assertEquals(listOf(1, 3, 2, 9), server.queueIds())
    }

    @Test
    fun ownCompletionLeavesTheQueueOnce() = runBlocking {
        val phone = device("phone")
        webQueue(4)
        phone.sync()

        phone.complete(4)
        phone.syncRepeatedly(2)

        assertEquals(emptyList<Int>(), server.queueIds())
        assertEquals(0, phone.pendingCount())
    }

    // --- Merged episode ids (item 2) ---

    @Test
    fun removalWithAnOldIdReachesTheMergedEpisode() = runBlocking {
        val phone = device("phone")
        webQueue(40)
        phone.sync()
        server.mergeEpisode(40, into = 4)

        phone.remove(40)
        phone.sync()

        assertEquals(emptyList<Int>(), server.queueIds())
        assertEquals(emptyList<Int>(), phone.localQueue())
        assertEquals(0, phone.pendingCount())
        assertEquals(listOf(mapOf(40 to 4)), phone.merges)
    }

    @Test
    fun addWithAnOldIdCreatesNoDuplicateAndSettles() = runBlocking {
        val phone = device("phone")
        webQueue(4, 1) // 1, 4
        phone.sync()
        server.mergeEpisode(40, into = 4)

        phone.add(40) // a stale page still shows the old id
        val report = phone.sync()

        assertTrue(report.failures.isEmpty())
        assertEquals(listOf(1, 4), server.queueIds())
        assertEquals(2, server.rawQueue().size)
        assertEquals(listOf(1, 4), phone.localQueue())
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun progressWithAnOldIdLandsOnTheMergedEpisodeWithoutATwin() = runBlocking {
        val phone = device("phone")
        phone.listen(40, fromSeconds = 100, toSeconds = 200)
        server.mergeEpisode(40, into = 4)

        phone.sync()

        assertEquals(200, server.episode(4)!!.listenSeconds)
        assertNull(server.episode(40))
        assertEquals(emptyList<Int>(), server.queueIds())
        assertNull(phone.repository.progress(40))
        assertEquals(200L, phone.repository.progress(4)!!.positionMs / 1_000)
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun twoPendingRowsForOneMergedEpisodeKeepTheNewerIntent() = runBlocking {
        val phone = device("phone")
        phone.listen(40, fromSeconds = 100, toSeconds = 600) // older intent, old id
        phone.listen(4, fromSeconds = 2_000, toSeconds = 2_400) // newer intent, merged id
        server.mergeEpisode(40, into = 4)
        phone.repository.remapEpisodeIds(mapOf(40 to 4))

        assertNull(phone.repository.progress(40))
        assertEquals(2_400L, phone.repository.progress(4)!!.positionMs / 1_000)
        phone.sync()
        assertEquals(2_400, server.episode(4)!!.listenSeconds)
        assertEquals(0, phone.pendingCount())
    }

    // --- Downloads the engine never touches again (BL-005) ---

    @Test
    fun aDownloadUnderAnOldIdFollowsTheMergeOnce() = runBlocking {
        val phone = device("phone")
        phone.downloads += listOf(40, 5)
        server.mergeEpisode(40, into = 4)

        phone.sync()

        assertEquals(setOf(4, 5), phone.downloads)
        assertEquals(listOf(mapOf(40 to 4)), phone.merges)
        val reads = server.callsTo(METADATA).size
        assertEquals(2, reads)

        phone.restartEngine()
        phone.sync()
        assertEquals(reads, server.callsTo(METADATA).size)
    }

    @Test
    fun aFailedReadLeavesTheCheckForTheNextPass() = runBlocking {
        val phone = device("phone")
        phone.downloads += 40
        server.mergeEpisode(40, into = 4)
        server.failNext(METADATA, Fault.Status(503))

        val report = phone.sync()
        assertTrue(report.failures.isEmpty())
        assertEquals(setOf(40), phone.downloads)

        phone.sync()
        assertEquals(setOf(4), phone.downloads)
    }

    @Test
    fun anEpisodeThatNeverAnswersIsGivenUpAfterThreePasses() = runBlocking {
        val phone = device("phone")
        phone.downloads += 40
        server.mergeEpisode(40, into = 4)
        server.failNext(METADATA, Fault.Status(500), Fault.Status(500), Fault.Status(500))

        repeat(3) { phone.sync() }
        val reads = server.callsTo(METADATA).size
        phone.sync()

        assertEquals(3, reads)
        assertEquals(reads, server.callsTo(METADATA).size)
        assertEquals(setOf(40), phone.downloads)
    }

    @Test
    fun manyDownloadsAreCheckedAFewPerPass() = runBlocking {
        val phone = device("phone")
        (1..9).forEach { phone.downloads += it }
        phone.downloads += 40
        server.mergeEpisode(40, into = 4)

        phone.sync()
        assertEquals(8, server.callsTo(METADATA).size)
        phone.sync()
        phone.sync()

        assertEquals(10, server.callsTo(METADATA).size)
        assertEquals((1..9).toSet(), phone.downloads)
    }

    @Test
    fun aDownloadOfADeletedEpisodeKeepsItsId() = runBlocking {
        val phone = device("phone")
        phone.downloads += 77 // gone from the server: the file stays on the phone

        phone.sync()

        assertEquals(setOf(77), phone.downloads)
        assertTrue(phone.merges.isEmpty())
    }

    @Test
    fun noCheckBeforePinePods091() = runBlocking {
        server.version = "0.9.0"
        server.queue091 = false
        val phone = device("phone")
        phone.downloads += 40

        phone.sync()

        assertTrue(server.callsTo(METADATA).isEmpty())
        assertEquals(setOf(40), phone.downloads)

        // The upgrade migration merges at 0.9.1: the next pass on the new version checks once.
        server.version = "0.9.2"
        server.queue091 = true
        server.mergeEpisode(40, into = 4)
        phone.repository.saveServerSettings(phone.repository.autoCompleteSeconds() ?: 0, "0.9.2")
        phone.sync()
        assertEquals(setOf(4), phone.downloads)
    }

    // --- An added episode the server does not show (CYCLE-1.2.8 §1.6) ---

    @Test
    fun deletedEpisodeAnswers404ToQueuePodAndDoesNotHoldUpTheRestOfTheQueue() = runBlocking {
        val phone = device("phone")
        phone.add(5)
        phone.add(6)
        server.deleteEpisode(5)

        phone.sync()
        // 0.9.2 refuses queue_pod for an episode outside the user's podcasts: the rest still goes.
        assertEquals(listOf(6), server.queueIds())
        assertEquals("one pass is not proof of a deletion", 0, phone.repository.deadLetterCount())

        phone.wallMs += 6 * 60_000L
        phone.sync()
        assertEquals(1, phone.repository.deadLetterCount())
        assertEquals(0, phone.pendingCount())
        assertEquals(listOf(6), server.queueIds())
    }

    @Test
    fun aMomentary404IsNotTakenForADeletedEpisode() = runBlocking {
        val phone = device("phone")
        phone.add(5)
        // The user's case of 11.12: the episode exists, yet one pass saw it missing.
        server.failNext("/api/data/queue_pod", Fault.Status(404, """{"detail":"Episode not found"}""", "application/json"))
        server.failNext(METADATA, Fault.Status(404, """{"detail":"Episode not found"}""", "application/json"))

        phone.sync()
        phone.wallMs += 6 * 60_000L
        phone.sync()

        assertEquals(listOf(5), server.queueIds())
        assertEquals(0, phone.repository.deadLetterCount())
        assertEquals(0, phone.pendingCount())
    }

    /** CYCLE-1.2.8 §1.5: a start without network keeps the position the device already had. */
    @Test
    fun aStartWithoutNetworkKeepsTheSavedPosition() = runBlocking {
        val phone = device("phone")
        phone.listen(5, 0, 880)
        phone.sync()
        assertEquals(880, server.episode(5)!!.listenSeconds)

        // A new process with no way to the server: nothing it fails to read may move the position.
        phone.restartEngine()
        server.offline = true
        phone.sync()
        assertEquals(880L, phone.resumeSeconds(5))

        // Listening offline goes on from there and reaches the server once it answers again.
        phone.listen(5, 880, 940)
        server.offline = false
        phone.elapsedMs += 6 * 60_000L
        phone.sync()
        assertEquals(940, server.episode(5)!!.listenSeconds)
        assertEquals(940L, phone.resumeSeconds(5))
    }

    @Test
    fun twoAddsAtTheEndKeepTheirOrderWhenTheFirstIsHeld() = runBlocking {
        val phone = device("phone")
        phone.add(7)
        phone.sync()
        phone.add(5)
        phone.add(8)
        momentary404()

        phone.sync()
        phone.secondPass()

        assertEquals(listOf(7, 5, 8), server.queueIds())
        assertEquals(listOf(7, 5, 8), phone.localQueue())
    }

    @Test
    fun removingTheAnchorOfAHeldAddWaitsForIt() = runBlocking {
        val phone = device("phone")
        phone.add(3)
        phone.add(7)
        phone.sync()
        phone.add(5, index = 1) // after 3
        phone.remove(3)
        momentary404()

        phone.sync()
        phone.secondPass()

        assertEquals(listOf(5, 7), server.queueIds())
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun anAddTheServerKeepsRefusingGivesUpAfterHalfAnHour() = runBlocking {
        val phone = device("phone")
        phone.add(5)
        repeat(3) { server.failNext("/api/data/queue_pod", Fault.Status(404, """{"detail":"Episode not found"}""", "application/json")) }

        phone.sync()
        phone.secondPass()
        assertEquals(0, phone.repository.deadLetterCount())
        phone.elapsedMs += 31 * 60_000L
        phone.wallMs += 31 * 60_000L
        phone.sync()

        assertEquals(1, phone.repository.deadLetterCount())
        assertEquals(0, phone.pendingCount())
    }

    // --- Review of 14.12.2026: an add held for a recheck must not let later intents overtake it ---

    private fun momentary404() {
        server.failNext("/api/data/queue_pod", Fault.Status(404, """{"detail":"Episode not found"}""", "application/json"))
        server.failNext(METADATA, Fault.Status(404, """{"detail":"Episode not found"}""", "application/json"))
    }

    private suspend fun SyncDevice.secondPass() {
        elapsedMs += 6 * 60_000L
        wallMs += 6 * 60_000L
        sync()
    }

    @Test
    fun aClearAfterAHeldAddStillEmptiesTheQueue() = runBlocking {
        val phone = device("phone")
        phone.add(7)
        phone.sync()
        phone.add(5)
        phone.clear()
        momentary404()

        phone.sync()
        phone.secondPass()

        // The user cleared the queue after adding 5: the newest intent wins (P0).
        assertEquals(emptyList<Int>(), server.queueIds())
        assertEquals(0, phone.pendingCount())
        assertEquals(0, phone.repository.deadLetterCount())
    }

    @Test
    fun aMoveAfterAHeldAddKeepsItsPlace() = runBlocking {
        val phone = device("phone")
        phone.add(7)
        phone.sync()
        phone.add(5)
        phone.move(5, 0)
        momentary404()

        phone.sync()
        phone.secondPass()

        assertEquals(listOf(5, 7), server.queueIds())
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun anAddAnchoredOnAHeldAddKeepsItsPlace() = runBlocking {
        val phone = device("phone")
        phone.add(7)
        phone.sync()
        phone.add(5, index = 0)
        phone.add(8, index = 1)
        momentary404()

        phone.sync()
        phone.secondPass()

        assertEquals(listOf(5, 8, 7), server.queueIds())
        assertEquals(0, phone.pendingCount())
    }

    @Test
    fun aRecheckSoonAfterTheFirstDoesNotDeadLetter() = runBlocking {
        val phone = device("phone")
        phone.add(5)
        server.deleteEpisode(5)

        phone.sync()
        // The foreground poll comes back in 13 s: too soon to call the episode gone.
        phone.wallMs += 13_000L
        phone.sync()
        assertEquals(0, phone.repository.deadLetterCount())

        phone.secondPass()
        assertEquals(1, phone.repository.deadLetterCount())
    }

    @Test
    fun anExistingEpisodeTheServerRefusesIsRetriedNotDeadLettered() = runBlocking {
        val phone = device("phone")
        phone.add(5)
        // queue_pod says 404 on two passes, yet the episode's metadata answers: not a deletion.
        repeat(2) { server.failNext("/api/data/queue_pod", Fault.Status(404, """{"detail":"Episode not found"}""", "application/json")) }

        phone.sync()
        phone.secondPass()
        assertEquals(0, phone.repository.deadLetterCount())

        phone.secondPass()
        assertEquals(listOf(5), server.queueIds())
        assertEquals(0, phone.pendingCount())
    }

    // --- The price of an addition (PP-06) ---

    @Test
    fun anAdditionCostsFiveRequestsAndABatchSharesThem() = runBlocking {
        val phone = device("phone")
        webQueue(1, 2, 3)
        phone.sync()
        suspend fun cost(vararg ids: Int): List<String> {
            val before = server.calls().size
            ids.forEach { phone.add(it) }
            phone.sync()
            return server.calls().drop(before).map { it.path.substringAfterLast("/") }
        }

        val read = "get_queued_episodes"
        // Read, add, the whole order (the server chose its own place), check, and the closing read.
        assertEquals(listOf(read, "queue_pod", "reorder_queue", read, read), cost(9))
        // Added within one pass, episodes cost one request more each: 8 for four, not 20.
        assertEquals(listOf(read) + List(4) { "queue_pod" } + listOf("reorder_queue", read, read), cost(4, 5, 6, 7))
        // A pass with nothing to send.
        assertEquals(listOf(read), cost())
        assertEquals(listOf(3, 2, 1, 9, 4, 5, 6, 7), server.queueIds())
    }

    private companion object {
        const val METADATA = "/api/data/get_episode_metadata"
        const val REORDER = "/api/data/reorder_queue"
        const val RECORD = "/api/data/record_listen_duration"
    }
}
