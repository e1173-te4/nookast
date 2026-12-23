package ru.e1173.nookast.sync

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ru.e1173.nookast.core.sync.EpisodeLabel
import ru.e1173.nookast.data.local.EpisodeLabelEntity
import ru.e1173.nookast.testing.FakePinePodsServer
import ru.e1173.nookast.testing.FakePinePodsServer.Fault
import ru.e1173.nookast.testing.SyncDevice

/** The user's own PinePods labels, shown and never changed (BL-081, DEC-094, docs/SYNC.md §7.3). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EpisodeLabelsScenariosTest {
    private lateinit var server: FakePinePodsServer
    private val devices = mutableListOf<SyncDevice>()

    @Before
    fun setUp() {
        server = FakePinePodsServer().start()
        server.version = "0.9.3"
        server.queue091 = true
        (1..6).forEach { server.addEpisode(it) }
    }

    @After
    fun tearDown() {
        devices.forEach(SyncDevice::close)
        server.close()
    }

    private fun device(name: String = "phone") =
        SyncDevice(RuntimeEnvironment.getApplication(), server, name).also { devices += it }

    private fun labelWrites() = server.calls().filter { "/labels" in it.path && it.body != null }

    @Test
    fun labelsOfAnEpisodeComeByNameWithTheirColours() = runBlocking {
        val work = server.webLabel("work", color = "blue")
        val again = server.webLabel("Again", color = "green")
        server.webAssign(work, 1)
        server.webAssign(again, 1)
        server.webAssign(work, 2, youtube = true)
        val phone = device()

        phone.sync()

        assertEquals(mapOf(1 to listOf(EpisodeLabel("Again", "green"), EpisodeLabel("work", "blue"))), phone.shownLabels())
        assertTrue("showing changes nothing on the server", labelWrites().isEmpty())
    }

    @Test
    fun theLabelOfNotListeningIsNotShown() = runBlocking {
        val own = server.webLabel("Work")
        server.webAssign(own, 1)
        val phone = device()
        phone.hide(1)
        phone.sync()
        phone.sync()

        assertEquals(setOf(1), phone.hiddenIds())
        assertEquals(mapOf(1 to listOf(EpisodeLabel("Work", "gray"))), phone.shownLabels())
    }

    @Test
    fun theLabelOfNotListeningStaysOutAfterARenameElsewhere() = runBlocking {
        val phone = device()
        phone.hide(1)
        phone.sync()
        server.webRenameLabel(server.labels().single().id, "Skip these")

        phone.sync()

        assertEquals(setOf(1), phone.hiddenIds())
        assertTrue(phone.shownLabels().isEmpty())
    }

    @Test
    fun theLabelLeftBehindByARenameIsNotShown() = runBlocking {
        val phone = device()
        phone.hide(1)
        phone.sync()
        val taken = server.webLabel("Skip these")
        server.webAssign(taken, 3)
        // The episodes move to the label that exists; the read after it fails.
        phone.chooseLabel("Skip these", renameOld = true)
        server.failNext("/api/data/labels/assignments", Fault.Delay(0), Fault.Status(500, "x"), Fault.Status(500, "x"), Fault.Status(500, "x"))
        phone.sync()

        assertEquals("Skip these", phone.labelName())
        assertTrue("${phone.shownLabels()}", phone.shownLabels().isEmpty())

        phone.syncRepeatedly()
        assertEquals(setOf(1, 3), phone.hiddenIds())
        assertTrue(phone.shownLabels().isEmpty())
    }

    @Test
    fun aLabelLeftWithoutARenameIsAnOrdinaryOneAgain() = runBlocking {
        val phone = device()
        phone.hide(1)
        phone.sync()
        val old = phone.labelName()!!
        phone.chooseLabel("Skip these", renameOld = false)
        phone.sync()

        assertEquals(listOf(old), phone.shownLabels().getValue(1).map { it.name })
    }

    @Test
    fun aRenameAColourAndADeletionReachTheDevice() = runBlocking {
        val label = server.webLabel("Work", color = "blue")
        server.webAssign(label, 1)
        val phone = device()
        phone.sync()

        server.webRenameLabel(label, "Job")
        server.webRecolorLabel(label, "red")
        phone.sync()
        assertEquals(mapOf(1 to listOf(EpisodeLabel("Job", "red"))), phone.shownLabels())

        server.webDeleteLabel(label)
        phone.sync()
        assertTrue(phone.shownLabels().isEmpty())
    }

    @Test
    fun aLabelTakenOffTheLastEpisodeDisappears() = runBlocking {
        val label = server.webLabel("Work")
        server.webAssign(label, 1)
        val phone = device()
        phone.sync()
        server.webUnassign(label, 1)

        phone.sync()

        assertTrue(phone.shownLabels().isEmpty())
    }

    @Test
    fun aFailedReadKeepsWhatIsShown() = runBlocking {
        val label = server.webLabel("Work")
        server.webAssign(label, 1)
        val phone = device()
        phone.sync()
        server.webRenameLabel(label, "Job")
        server.failNext("/api/data/labels/assignments", Fault.Status(500, "x"), Fault.Status(500, "x"), Fault.Status(500, "x"))

        phone.sync()
        phone.restartEngine()

        assertEquals(mapOf(1 to listOf(EpisodeLabel("Work", "gray"))), phone.shownLabels())
    }

    @Test
    fun anOlderAnswerAndOneFromBeforeASignOutAreNotApplied() = runBlocking {
        val label = server.webLabel("Work")
        server.webAssign(label, 1)
        val phone = device()
        val old = phone.repository.reserveTicket()
        phone.sync()
        val shown = phone.shownLabels()
        val stale = listOf(EpisodeLabelEntity(2, 9, "Old", "red"))

        assertFalse(phone.repository.observeHidden(phone.repository.databaseGeneration, old, emptySet(), stale))
        assertFalse(phone.repository.observeHidden(phone.repository.databaseGeneration - 1, phone.repository.reserveTicket(), emptySet(), stale))

        assertEquals(shown, phone.shownLabels())
    }

    @Test
    fun aServerPutBackToAnOlderVersionShowsNone() = runBlocking {
        val label = server.webLabel("Work")
        server.webAssign(label, 1)
        val phone = device()
        phone.sync()
        assertEquals(setOf(1), phone.shownLabels().keys)

        server.version = "0.9.2"
        // The first pass meets the missing route, the next one reads the version again.
        phone.syncRepeatedly(2)

        assertTrue(phone.shownLabels().isEmpty())
    }

    @Test
    fun labelsFollowAMergedEpisode() = runBlocking {
        val label = server.webLabel("Work")
        server.webAssign(label, 1)
        server.webAssign(label, 5)
        val phone = device()
        phone.sync()

        phone.repository.remapEpisodeIds(mapOf(1 to 5))

        assertEquals(mapOf(5 to listOf(EpisodeLabel("Work", "gray"))), phone.shownLabels())
    }

    @Test
    fun signingOutClearsTheTable() = runBlocking {
        val label = server.webLabel("Work")
        server.webAssign(label, 1)
        val phone = device()
        phone.sync()

        phone.database.clearAllTables()

        assertTrue(phone.database.episodeLabelDao().all().isEmpty())
    }

    /** The same process signs in again within the minute between two reads. */
    @Test
    fun labelsComeBackAtOnceAfterSigningOutAndIn() = runBlocking {
        val label = server.webLabel("Work")
        server.webAssign(label, 1)
        val phone = SyncDevice(RuntimeEnvironment.getApplication(), server, "phone", hiddenReadEveryMs = 60_000).also { devices += it }
        phone.syncRepeatedly(2)
        assertEquals(setOf(1), phone.shownLabels().keys)

        phone.repository.onDatabaseClearing()
        phone.database.clearAllTables()
        phone.repository.onDatabaseCleared()
        phone.syncRepeatedly(2)

        assertEquals(setOf(1), phone.shownLabels().keys)
    }
}
