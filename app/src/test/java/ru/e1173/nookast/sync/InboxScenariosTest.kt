package ru.e1173.nookast.sync

import android.app.Application
import java.time.Duration
import kotlinx.coroutines.flow.first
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
import org.robolectric.shadows.ShadowSystemClock
import ru.e1173.nookast.core.sync.InboxRepository
import ru.e1173.nookast.core.sync.SyncFailure
import ru.e1173.nookast.data.local.PodcastMutationKind
import ru.e1173.nookast.data.local.PodcastOutboxEntity
import ru.e1173.nookast.data.local.SyncStore
import ru.e1173.nookast.testing.FakePinePodsServer
import ru.e1173.nookast.testing.FakePinePodsServer.Fault
import ru.e1173.nookast.testing.SyncDevice

/** The inbox of PinePods 0.9.3 on the phone (BL-070, docs/SYNC.md §7.2). Episodes 1–4, newest first. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class InboxScenariosTest {
    private lateinit var server: FakePinePodsServer
    private val devices = mutableListOf<SyncDevice>()

    @Before
    fun setUp() {
        server = FakePinePodsServer().start()
        server.version = "0.9.3"
        server.queue091 = true
        (1..3).forEach { server.addEpisode(it) }
        server.addEpisode(4, podcastId = 2)
    }

    @After
    fun tearDown() {
        devices.forEach(SyncDevice::close)
        server.close()
    }

    private suspend fun phone(name: String = "phone"): SyncDevice =
        SyncDevice(RuntimeEnvironment.getApplication(), server, name).also {
            devices += it
            assertNull(it.refreshInbox())
        }

    // --- Dismissing ---

    @Test
    fun `an episode dismissed offline leaves at once and reaches the server later`() = runBlocking {
        val phone = phone()
        server.offline = true
        phone.repository.inbox.dismiss(listOf(3))
        assertEquals(listOf(4, 2, 1), phone.inbox())
        assertEquals(SyncFailure.TRANSIENT, phone.refreshInbox())
        phone.sync()
        assertEquals("the last list stays", listOf(4, 2, 1), phone.inbox())
        server.offline = false
        phone.syncRepeatedly(2)
        assertEquals(listOf(4, 2, 1), server.inboxIds())
        phone.refreshInbox()
        assertEquals(listOf(4, 2, 1), phone.inbox())
        assertEquals(0, phone.repository.pendingSummary().total)
    }

    @Test
    fun `an answer asked for before the dismissal does not bring the episode back`() = runBlocking {
        val phone = phone()
        server.beforeInboxAnswer = { runBlocking { phone.repository.inbox.dismiss(listOf(3)); phone.sync() } }
        phone.refreshInbox()
        assertEquals("delivered while the old answer was on its way", listOf(4, 2, 1), server.inboxIds())
        assertEquals(listOf(4, 2, 1), phone.inbox())
    }

    @Test
    fun `a lost answer to the dismissal is repeated without harm`() = runBlocking {
        val phone = phone()
        phone.repository.inbox.dismiss(listOf(3))
        server.failNext("/api/data/inbox/dismiss", Fault.LoseResponse)
        phone.sync()
        assertEquals(listOf(4, 2, 1), phone.inbox())
        phone.syncRepeatedly(2)
        assertTrue(phone.repository.inbox.pendingDismissals().isEmpty())
        assertEquals(listOf(4, 2, 1), server.inboxIds())
    }

    // --- Undo ---

    @Test
    fun `undo before the delivery leaves the server as it was`() = runBlocking {
        val phone = phone()
        server.offline = true
        phone.repository.inbox.dismiss(listOf(3))
        phone.repository.inbox.restore(listOf(3))
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        server.offline = false
        phone.syncRepeatedly(2)
        assertEquals(listOf(4, 3, 2, 1), server.inboxIds())
    }

    @Test
    fun `undo after a newer answer shows the episode at once, offline too`() = runBlocking {
        val phone = phone()
        phone.repository.inbox.dismiss(listOf(3))
        phone.sync()
        phone.refreshInbox()
        phone.refreshInbox()
        server.offline = true
        phone.repository.inbox.restore(listOf(3))
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        server.offline = false
        phone.syncRepeatedly(2)
        assertEquals(listOf(4, 3, 2, 1), server.inboxIds())
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
    }

    @Test
    fun `an answer asked for before the undo does not take the episode away again`() = runBlocking {
        val phone = phone()
        phone.repository.inbox.dismiss(listOf(3))
        phone.sync()
        server.beforeInboxAnswer = { runBlocking { phone.repository.inbox.restore(listOf(3)); phone.repository.inbox.confirmDismissals(phone.repository.inbox.pendingDismissals(), phone.repository.databaseGeneration) } }
        phone.refreshInbox()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
    }

    // --- Another device ---

    @Test
    fun `what another device dismissed or put back shows after the next answer`() = runBlocking {
        val phone = phone()
        phone.repository.inbox.dismiss(listOf(3))
        phone.sync()
        server.webRestore(3)
        server.webDismiss(1)
        phone.refreshInbox()
        assertEquals(listOf(4, 3, 2), phone.inbox())
    }

    // --- Other actions ---

    @Test
    fun `queued, started, finished and saved episodes leave the list offline`() = runBlocking {
        val phone = phone()
        server.offline = true
        phone.add(4)
        assertEquals(listOf(3, 2, 1), phone.inbox())
        phone.listen(3, 1, 11)
        assertEquals(listOf(2, 1), phone.inbox())
        phone.complete(2)
        assertEquals(listOf(1), phone.inbox())
        phone.save(1)
        assertEquals(emptyList<Int>(), phone.inbox())
        server.offline = false
        phone.syncRepeatedly(2)
        assertEquals("delivered, and the list is still the old one", emptyList<Int>(), phone.inbox())
        phone.refreshInbox()
        assertEquals(emptyList<Int>(), phone.inbox())
    }

    @Test
    fun `an old answer does not bring back a saved episode`() = runBlocking {
        val phone = phone()
        server.beforeInboxAnswer = { runBlocking { phone.save(3); phone.sync() } }
        phone.refreshInbox()
        assertEquals(listOf(3), server.savedIds())
        assertEquals(listOf(4, 2, 1), phone.inbox())
        phone.save(3, saved = false)
        phone.sync()
        phone.refreshInbox()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
    }

    @Test
    fun `an episode queued by a swipe comes back when that is undone after a newer answer`() = runBlocking {
        val phone = phone()
        phone.add(3)
        phone.sync()
        phone.refreshInbox()
        assertEquals(listOf(4, 2, 1), phone.inbox())
        server.offline = true
        phone.remove(3)
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        server.offline = false
        phone.syncRepeatedly(2)
        phone.refreshInbox()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
    }

    @Test
    fun `an episode downloaded only on the phone stays`() = runBlocking {
        val phone = phone()
        phone.downloads += 3
        phone.sync()
        phone.refreshInbox()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        server.serverDownload(2)
        phone.refreshInbox()
        assertEquals("downloaded on the server is dealt with", listOf(4, 3, 1), phone.inbox())
    }

    // --- Up Next ---

    @Test
    fun `an answer asked for before the removal reached the server keeps the episode`() = runBlocking {
        val phone = phone()
        phone.add(3)
        phone.sync()
        phone.refreshInbox()
        phone.remove(3)
        // The Feed is opened at once: on the server the episode is still queued.
        phone.refreshInbox()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        phone.sync()
        assertEquals("delivered later than the answer", listOf(4, 3, 2, 1), phone.inbox())
    }

    @Test
    fun `an answer on its way while the swipe is undone keeps the episode`() = runBlocking {
        val phone = phone()
        phone.add(3)
        phone.sync()
        server.beforeInboxAnswer = { runBlocking { phone.remove(3) } }
        phone.refreshInbox()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        phone.sync()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
    }

    @Test
    fun `an episode the list never had comes with the removal from Up Next`() = runBlocking {
        server.webQueue(3)
        val phone = phone()
        phone.sync()
        assertEquals(listOf(4, 2, 1), phone.inbox())
        phone.remove(3)
        phone.sync()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        assertEquals("one read for the removal", 2, server.calls().count { it.path.startsWith("/api/data/inbox") })
        phone.syncRepeatedly(3)
        assertEquals(2, server.calls().count { it.path.startsWith("/api/data/inbox") })
    }

    @Test
    fun `leaving Up Next does not bring back what was dealt with before`() = runBlocking {
        val phone = phone()
        phone.listen(1, 1, 11)
        phone.repository.inbox.dismiss(listOf(2))
        phone.save(3)
        phone.repository.inbox.choosePodcast(2, false)
        (1..4).forEach { phone.add(it) }
        phone.syncRepeatedly(2)
        phone.refreshInbox()
        phone.refreshInbox()
        server.offline = true
        (1..4).forEach { phone.remove(it) }
        assertEquals("started, dismissed, saved, kept out", emptyList<Int>(), phone.inbox())
        server.offline = false
        phone.syncRepeatedly(2)
        assertEquals(emptyList<Int>(), phone.inbox())
    }

    // --- Clear all ---

    @Test
    fun `clearing the list spares an episode that arrived meanwhile`() = runBlocking {
        val phone = phone()
        server.addEpisode(5)
        phone.repository.inbox.dismiss(phone.inbox())
        assertEquals(emptyList<Int>(), phone.inbox())
        phone.sync()
        phone.refreshInbox()
        assertEquals(listOf(5), phone.inbox())
        phone.repository.inbox.restore(listOf(1, 2, 3, 4))
        phone.sync()
        assertEquals(listOf(5, 4, 3, 2, 1), phone.inbox())
    }

    // --- Long lists ---

    @Test
    fun `a page that fails leaves the old list whole`() = runBlocking {
        val phone = phone()
        (5..260).forEach { server.addEpisode(it) }
        server.failNext("/api/data/inbox", Fault.Delay(0), Fault.Status(503))
        assertEquals(SyncFailure.TRANSIENT, phone.refreshInbox())
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        phone.refreshInbox()
        assertEquals(260, phone.inbox().size)
        phone.repository.inbox.dismiss(phone.inbox())
        phone.sync()
        assertEquals(emptyList<Int>(), server.inboxIds())
    }

    // --- Podcasts ---

    @Test
    fun `a podcast kept out here takes its episodes along until it is let back in the web app`() = runBlocking {
        val phone = phone()
        server.offline = true
        phone.repository.inbox.choosePodcast(2, false)
        assertEquals(listOf(3, 2, 1), phone.inbox())
        server.offline = false
        phone.syncRepeatedly(2)
        assertFalse(server.podcastInbox(2))
        server.webPodcastInbox(2, true)
        phone.refreshInbox()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        phone.engine.refreshPodcastInbox(2)
        assertEquals(true, phone.repository.inbox.observePodcast(2).first())
    }

    @Test
    fun `a podcast let back brings its episodes with the delivery`() = runBlocking {
        server.webPodcastInbox(2, false)
        val phone = phone()
        assertEquals(listOf(3, 2, 1), phone.inbox())
        phone.engine.refreshPodcastInbox(2)
        assertEquals(false, phone.repository.inbox.observePodcast(2).first())
        phone.repository.inbox.choosePodcast(2, true)
        phone.sync()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
    }

    @Test
    fun `a pass that hangs does not send an old podcast choice after a newer one`() = runBlocking {
        val phone = phone()
        phone.repository.inbox.choosePodcast(1, false)
        phone.repository.inbox.choosePodcast(2, false)
        server.beforePodcastInbox = {
            runBlocking {
                phone.repository.inbox.choosePodcast(2, true)
                phone.repository.inbox.confirmPodcast(phone.repository.inbox.pendingPodcasts().single { it.podcastId == 2 }, phone.repository.databaseGeneration)
            }
        }
        phone.sync()
        assertTrue(server.podcastInbox(2))
        assertFalse(server.podcastInbox(1))
    }

    @Test
    fun `an answer does not undo a podcast choice that waits here`() = runBlocking {
        val phone = phone()
        phone.repository.inbox.choosePodcast(2, false)
        phone.engine.refreshPodcastInbox(2)
        assertEquals(false, phone.repository.inbox.observePodcast(2).first())
    }

    @Test
    fun `an unsubscribed podcast leaves at once and an old answer does not bring it back`() = runBlocking {
        val phone = phone()
        server.beforeInboxAnswer = {
            runBlocking {
                SyncStore(phone.database).stagePodcastRemoval(PodcastOutboxEntity("op", PodcastMutationKind.REMOVE, 2, sequence = 0, createdAtEpochMs = 1))
                assertEquals(listOf(3, 2, 1), phone.inbox())
                phone.sync()
            }
        }
        phone.refreshInbox()
        assertEquals(listOf(3, 2, 1), phone.inbox())
    }

    // --- Servers and accounts ---

    @Test
    fun `an older or unknown server has no inbox and is not asked`() = runBlocking {
        server.version = "0.9.2"
        val phone = phone()
        assertFalse(phone.repository.inbox.observe().first().available)
        phone.sync()
        assertEquals(emptyList<Any>(), server.calls().filter { "inbox" in it.path })
        assertFalse(SyncDevice(RuntimeEnvironment.getApplication(), server, "new").also { devices += it }.repository.inbox.observe().first().available)
    }

    @Test
    fun `a server put back to an older version keeps the choices waiting`() = runBlocking {
        val phone = phone()
        phone.repository.inbox.dismiss(listOf(3))
        phone.repository.inbox.choosePodcast(2, false)
        server.version = "0.9.2"
        phone.syncRepeatedly(4)
        assertEquals(0, phone.repository.pendingSummary().deadLetters)
        assertEquals(2, phone.repository.inbox.pendingCount())
        assertEquals("nothing to send to this server", 0, phone.repository.inbox.deliverableCount())
        assertFalse(phone.repository.inbox.observe().first().available)
        server.version = "0.9.3"
        // The version is read again within the hour.
        ShadowSystemClock.advanceBy(Duration.ofMinutes(61))
        phone.syncRepeatedly(2)
        assertEquals(listOf(2, 1), server.inboxIds())
    }

    @Test
    fun `an answer asked for before the database was cleared is thrown away`() = runBlocking {
        val phone = phone()
        phone.syncRepeatedly(5)
        val account = requireNotNull(phone.repository.account())
        server.beforeInboxAnswer = {
            runBlocking {
                phone.database.clearAllTables()
                phone.repository.onDatabaseCleared()
                phone.repository.adoptAccount(account.fingerprint, account.serverOrigin, account.userId)
            }
        }
        phone.refreshInbox()
        assertFalse(phone.repository.inbox.isLoaded())
        assertNull(phone.refreshInbox())
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
    }

    @Test
    fun `a pass of the previous account sends nothing the next one chose`() = runBlocking {
        val phone = phone()
        phone.hide(2)
        server.beforeNextAssignment = { runBlocking { phone.becomeAnother { dismiss(listOf(1)) } } }
        phone.sync()
        assertEquals(listOf(1), phone.repository.inbox.pendingDismissals().map { it.episodeId })
        assertTrue("sent with the old session", 1 in server.inboxIds())
    }

    @Test
    fun `a pass of the previous account settles no podcast choice of the next one`() = runBlocking {
        val phone = phone()
        phone.repository.inbox.choosePodcast(2, shown = false)
        val sent = phone.repository.inbox.pendingPodcasts().single().intentCounter
        // The next account counts from the start again, so its choice may carry the very same number.
        server.beforePodcastInbox = {
            runBlocking { phone.becomeAnother { do choosePodcast(2, shown = false) while (pendingPodcasts().single().intentCounter < sent) } }
        }
        phone.sync()
        assertEquals(1, phone.repository.inbox.pendingPodcasts().size)
    }

    /** The data of this account goes and another one signs in while a pass still runs. */
    private suspend fun SyncDevice.becomeAnother(then: suspend InboxRepository.() -> Unit) {
        database.clearAllTables()
        repository.onDatabaseCleared()
        repository.adoptAccount("another", "https://other.invalid", 9)
        repository.saveServerSettings(null, "0.9.3")
        repository.inbox.then()
    }

    @Test
    fun `another label text keeps a return in sight while the inbox cannot be read`() = runBlocking {
        val phone = phone()
        phone.hide(3)
        phone.sync()
        repeat(3) { phone.refreshInbox() }
        server.failNext("/api/data/inbox", Fault.Status(503))
        phone.unhide(3)
        phone.sync()
        phone.chooseLabel("Skip these", renameOld = false)
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        phone.syncRepeatedly(2)
        phone.refreshInbox()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
    }

    @Test
    fun `an answer for the previous account is thrown away`() = runBlocking {
        val phone = phone()
        server.webDismiss(1)
        server.beforeInboxAnswer = {
            runBlocking {
                phone.database.clearAllTables()
                phone.repository.onDatabaseCleared()
                phone.repository.adoptAccount("another", "https://other.invalid", 9)
            }
        }
        phone.refreshInbox()
        assertFalse(phone.repository.inbox.isLoaded())
    }

    @Test
    fun `merged episodes keep the choice under the new id`() = runBlocking {
        val phone = phone()
        server.offline = true
        phone.repository.inbox.dismiss(listOf(3))
        phone.repository.remapEpisodeIds(mapOf(3 to 9))
        assertEquals(listOf(4, 2, 1), phone.inbox())
        assertEquals(listOf(9), phone.repository.inbox.pendingDismissals().map { it.episodeId })
    }

    @Test
    fun `a choice the server keeps refusing gives way to its own list`() = runBlocking {
        val phone = phone()
        phone.repository.inbox.dismiss(listOf(3))
        repeat(3) { server.failNext("/api/data/inbox/dismiss", Fault.Status(404, """{"message":"gone"}""", "application/json")) }
        phone.syncRepeatedly(3)
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        assertEquals(1, phone.repository.pendingSummary().deadLetters)
    }

    // --- Together with «Not listening» (BL-071) ---

    @Test
    fun `an episode marked not listening leaves the inbox at once and comes back with undo, offline too`() = runBlocking {
        val phone = phone()
        server.offline = true
        val undo = phone.hide(3)!!
        assertEquals(listOf(4, 2, 1), phone.inbox())
        phone.undoHide(undo)
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        phone.hide(2)
        server.offline = false
        phone.syncRepeatedly(2)
        phone.refreshInbox()
        assertEquals(listOf(4, 3, 1), phone.inbox())
        assertEquals(listOf(4, 3, 1), server.inboxIds())
    }

    @Test
    fun `an answer asked for before the mark does not bring the episode back`() = runBlocking {
        val phone = phone()
        server.beforeInboxAnswer = { runBlocking { phone.hide(3); phone.sync() } }
        phone.refreshInbox()
        assertEquals(listOf(4, 2, 1), phone.inbox())
    }

    @Test
    fun `an episode shown again after newer answers is back in the inbox`() = runBlocking {
        val phone = phone()
        phone.hide(3)
        phone.sync()
        phone.refreshInbox()
        phone.refreshInbox()
        server.offline = true
        phone.unhide(3)
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        server.offline = false
        phone.syncRepeatedly(2)
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        assertEquals(listOf(4, 3, 2, 1), server.inboxIds())
    }

    @Test
    fun `an episode hidden and shown again elsewhere comes with the next pass`() = runBlocking {
        val phone = phone()
        val tablet = phone("tablet")
        tablet.hide(3)
        tablet.sync()
        phone.refreshInbox()
        phone.sync()
        assertEquals(setOf(3), phone.hiddenIds())
        phone.unhide(3)
        phone.sync()
        assertEquals("the pass that delivered it read the list again", listOf(4, 3, 2, 1), phone.inbox())
    }

    @Test
    fun `shown again and then dismissed stays dismissed`() = runBlocking {
        val phone = phone()
        phone.hide(3)
        phone.sync()
        server.offline = true
        phone.unhide(3)
        phone.repository.inbox.dismiss(listOf(3))
        server.offline = false
        // The dismissal gets through first, the older choice only later.
        server.failNext("/api/data/labels", Fault.Status(503))
        phone.syncRepeatedly(3)
        phone.refreshInbox()
        assertEquals(emptySet<Int>(), phone.hiddenIds())
        assertEquals(listOf(4, 2, 1), server.inboxIds())
        assertEquals(listOf(4, 2, 1), phone.inbox())
    }

    @Test
    fun `dismissed, then hidden and shown again is back in the inbox`() = runBlocking {
        val phone = phone()
        phone.repository.inbox.dismiss(listOf(3))
        phone.sync()
        phone.hide(3)
        phone.sync()
        phone.unhide(3)
        phone.syncRepeatedly(2)
        assertEquals(listOf(4, 3, 2, 1), server.inboxIds())
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
    }

    @Test
    fun `another label text does not make an older return undo a later dismissal`() = runBlocking {
        val phone = phone()
        phone.hide(3)
        phone.sync()
        server.failNext("/api/data/labels", Fault.Status(503))
        phone.unhide(3)
        phone.sync()
        phone.repository.inbox.dismiss(listOf(3))
        phone.sync()
        assertEquals("the return still waits, the dismissal is there", 1, phone.pendingHidden())
        assertEquals(emptyList<Int>(), phone.repository.inbox.pendingDismissals().map { it.episodeId })
        phone.chooseLabel("Skip these", renameOld = false)
        phone.syncRepeatedly(3)
        phone.refreshInbox()
        assertEquals(0, phone.pendingHidden())
        assertEquals(listOf(4, 2, 1), server.inboxIds())
        assertEquals(listOf(4, 2, 1), phone.inbox())
    }

    @Test
    fun `an episode shown again stays in sight while the inbox cannot be read`() = runBlocking {
        val phone = phone()
        phone.hide(3)
        phone.sync()
        repeat(3) { phone.refreshInbox() }
        server.failNext("/api/data/inbox", Fault.Status(503))
        phone.unhide(3)
        phone.sync()
        phone.sync()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
        phone.refreshInbox()
        phone.sync()
        assertEquals(listOf(4, 3, 2, 1), phone.inbox())
    }

    @Test
    fun `undo of a mark on a dismissed episode leaves it dismissed`() = runBlocking {
        val phone = phone()
        phone.repository.inbox.dismiss(listOf(3))
        phone.sync()
        val undo = phone.hide(3)!!
        phone.sync()
        phone.undoHide(undo)
        assertEquals(listOf(4, 2, 1), phone.inbox())
        phone.syncRepeatedly(2)
        phone.refreshInbox()
        assertEquals(emptySet<Int>(), phone.hiddenIds())
        assertEquals(listOf(4, 2, 1), server.inboxIds())
        assertEquals(listOf(4, 2, 1), phone.inbox())
    }

    @Test
    fun `hidden out of Up Next does not turn up in the inbox, undo puts it back in the queue only`() = runBlocking {
        val phone = phone()
        phone.add(3)
        phone.syncRepeatedly(2)
        phone.refreshInbox()
        val undo = phone.hide(3)!!
        assertEquals(listOf(4, 2, 1), phone.inbox())
        phone.syncRepeatedly(2)
        assertEquals(listOf(4, 2, 1), phone.inbox())
        phone.undoHide(undo)
        phone.syncRepeatedly(2)
        assertEquals(listOf(3), server.queueIds())
        assertEquals(listOf(4, 2, 1), phone.inbox())
    }

    @Test
    fun `choices waiting for a newer server hold nothing back`() = runBlocking {
        val phone = phone()
        server.offline = true
        phone.repository.inbox.dismiss(listOf(3))
        phone.hide(2)
        server.offline = false
        server.version = "0.9.2"
        phone.syncRepeatedly(2)
        ShadowSystemClock.advanceBy(Duration.ofHours(2))
        assertFalse(phone.sync().held)
        assertFalse(phone.repository.hasPendingIntents())
        assertEquals("told to the user all the same", 2, phone.repository.pendingSummary().total)
    }
}
