package ru.e1173.nookast.offline

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.data.local.QueueListEntry

/** The record of downloads (BL-054, P-09): who may change it, and what a killed process leaves behind. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class EpisodeDownloadManagerTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val work = FakeDownloadJobs()
    private val errors = mutableListOf<String>()
    private var session: AuthSession? = null
    private fun manager() = testDownloads(context, work, errors) { session }
    private val downloads = manager()

    private fun entry(id: Int = 7) = QueueListEntry(
        episodeId = id,
        queuePosition = 0,
        episodeTitle = "Episode",
        podcastName = "Podcast",
        artworkUrl = null,
        mediaUrl = "https://host.example/$id.mp3",
        durationSeconds = 60,
        listenDurationSeconds = 0.0,
        completed = false,
        description = null,
        publishedAt = null,
        downloaded = false,
        refreshedAtEpochMs = 0,
    )

    private fun FakeDownloadJobs.Job.finish(manager: EpisodeDownloadManager = downloads, episodeId: Int = 7) {
        destination.parentFile!!.mkdirs()
        destination.writeBytes(ByteArray(10))
        manager.completeInApp(episodeId, destination, 10, id)
    }

    @Test
    fun `a finished job makes the episode available`() {
        assertEquals(EpisodeDownloadState.QUEUED, downloads.enqueue(entry()))
        assertEquals("a second tap starts nothing", EpisodeDownloadState.QUEUED, downloads.enqueue(entry()))
        assertEquals(1, work.enqueued.size)
        work.jobs.getValue(7).finish()
        assertEquals(EpisodeDownloadState.DOWNLOADED, downloads.state(7))
        assertEquals(listOf("Episode"), downloads.completedEpisodes().map { it.title })
    }

    @Test
    fun `a removed job cannot fail or finish the download started after it`() {
        downloads.enqueue(entry())
        val old = work.jobs.getValue(7)
        downloads.remove(7)
        downloads.enqueue(entry())
        val new = work.jobs.getValue(7)

        downloads.failInApp(7, old.id)
        assertEquals(EpisodeDownloadState.QUEUED, downloads.state(7))
        old.finish()
        assertEquals(EpisodeDownloadState.QUEUED, downloads.state(7))
        new.finish()
        assertEquals(EpisodeDownloadState.DOWNLOADED, downloads.state(7))
    }

    @Test
    fun `a job that ends after the removal leaves no file and no record`() {
        downloads.enqueue(entry())
        val job = work.jobs.getValue(7)
        downloads.remove(7)
        downloads.failInApp(7, job.id)
        job.finish()
        assertFalse(job.destination.exists())
        assertEquals(EpisodeDownloadState.NOT_DOWNLOADED, downloads.state(7))
    }

    @Test
    fun `the player's fill does not take over a queued download`() {
        downloads.enqueue(entry())
        assertNull(downloads.beginCacheFill(7, Uri.parse("https://host.example/7.mp3"), "Episode", "Podcast", ""))
        work.jobs.getValue(7).finish()
        assertEquals(EpisodeDownloadState.DOWNLOADED, downloads.state(7))
    }

    @Test
    fun `a fill completes its own record, and a stopped one leaves none`() {
        val file = downloads.beginCacheFill(7, Uri.parse("https://host.example/7.mp3"), "Episode", "Podcast", "")
        assertNotNull(file)
        file!!.writeBytes(ByteArray(10))
        downloads.completeInApp(7, file, 10)
        assertEquals(EpisodeDownloadState.DOWNLOADED, downloads.state(7))

        assertNotNull(downloads.beginCacheFill(8, Uri.parse("https://host.example/8.mp3"), "Episode", "Podcast", ""))
        downloads.cancelCacheFill(8)
        assertEquals(EpisodeDownloadState.NOT_DOWNLOADED, downloads.state(8))
    }

    @Test
    fun `a fill of a killed process does not block a download`() {
        downloads.beginCacheFill(7, Uri.parse("https://host.example/7.mp3"), "Episode", "Podcast", "")
        val restarted = manager()
        assertEquals(EpisodeDownloadState.NOT_DOWNLOADED, restarted.state(7))
        assertEquals(EpisodeDownloadState.QUEUED, restarted.enqueue(entry()))
        work.jobs.getValue(7).finish(restarted)
        assertEquals(EpisodeDownloadState.DOWNLOADED, restarted.state(7))
    }

    @Test
    fun `a record whose job is gone fails at the start and can be tried again`() {
        downloads.enqueue(entry(7))
        downloads.enqueue(entry(8))
        work.jobs.remove(7)
        val restarted = manager()
        restarted.settleInterrupted()
        assertEquals(EpisodeDownloadState.FAILED, restarted.state(7))
        assertEquals("a job that waits is left alone", EpisodeDownloadState.QUEUED, restarted.state(8))
        assertEquals(EpisodeDownloadState.QUEUED, restarted.enqueue(entry(7)))
    }

    @Test
    fun `a refused job is shown as failed`() {
        work.refuse = true
        assertEquals(EpisodeDownloadState.FAILED, downloads.enqueue(entry()))
        assertEquals(EpisodeDownloadState.FAILED, downloads.state(7))
        assertEquals(listOf("download no WorkManager"), errors)
    }

    @Test
    fun `an unreachable host is replaced by the server once`() {
        session = AuthSession(serverUrl = "https://pods.example", apiKey = "k", userId = 1)
        downloads.enqueue(entry())
        val rss = work.jobs.getValue(7)
        downloads.failInApp(7, rss.id)
        val server = work.jobs.getValue(7)
        assertTrue(server.url, server.url.startsWith("https://pods.example/"))
        assertFalse("the key is added when asking, not stored", server.url.contains("api_key"))
        assertEquals(EpisodeDownloadState.QUEUED, downloads.state(7))
        downloads.failInApp(7, server.id)
        assertEquals(EpisodeDownloadState.FAILED, downloads.state(7))
        assertEquals(2, work.enqueued.size)
    }

    @Test
    fun `downloads of the old system manager stay when finished and restart when not`() {
        val done = File(context.filesDir, "1.mp3").apply { writeBytes(ByteArray(5)) }
        context.getSharedPreferences("episode_downloads", Context.MODE_PRIVATE).edit {
            putLong("download_id_1", 41); putString("path_1", done.path); putBoolean("completed_1", true); putLong("expected_bytes_1", 5)
            putLong("download_id_7", 42); putString("path_7", File(context.filesDir, "7.mp3").path); putBoolean("completed_7", false)
        }
        assertEquals(EpisodeDownloadState.DOWNLOADED, downloads.state(1))
        assertEquals(EpisodeDownloadState.FAILED, downloads.state(7))
        assertEquals(EpisodeDownloadState.QUEUED, downloads.enqueue(entry()))
    }

    @Test
    fun `deleting all downloads keeps the open episode and its file`() {
        listOf(7, 8, -9).forEach { id ->
            downloads.enqueue(entry(id))
            work.jobs.getValue(id).finish(episodeId = id)
        }
        assertEquals(RemovableDownloads(2, 20, keepsOpen = true), downloads.removable(openEpisodeId = 7))

        assertEquals(setOf(8, -9), downloads.removeAllButOpen { 7 }.toSet())

        assertNotNull(downloads.localUriIfReady(7))
        assertEquals(listOf(7), downloads.completedEpisodes().map { it.episodeId })
        assertEquals(RemovableDownloads(0, 0, keepsOpen = true), downloads.removable(openEpisodeId = 7))
    }

    @Test
    fun `deleting all downloads stops the running ones and removes their parts`() {
        downloads.enqueue(entry(7))
        downloads.enqueue(entry(8))
        val parts = listOf(7, 8).map { id ->
            val file = work.jobs.getValue(id).destination
            file.parentFile!!.mkdirs()
            EpisodeTransfer.partOf(file).apply { writeBytes(ByteArray(3)) }
        }
        assertEquals(RemovableDownloads(1, 3, keepsOpen = true), downloads.removable(openEpisodeId = 7))

        downloads.removeAllButOpen { 7 }

        assertEquals(listOf(true, false), parts.map { it.exists() })
        assertEquals(setOf(7), work.jobs.keys)
        assertEquals(EpisodeDownloadState.QUEUED, downloads.state(7))
        assertEquals(EpisodeDownloadState.NOT_DOWNLOADED, downloads.state(8))
    }

    @Test
    fun `the player's fill of the open episode survives, another one goes`() {
        val open = downloads.beginCacheFill(7, Uri.parse("https://host.example/7.mp3"), "Episode", "Podcast", "")!!
        downloads.beginCacheFill(8, Uri.parse("https://host.example/8.mp3"), "Episode", "Podcast", "")
        downloads.removeAllButOpen { 7 }
        open.writeBytes(ByteArray(10))
        downloads.completeInApp(7, open, 10)
        assertEquals(EpisodeDownloadState.DOWNLOADED, downloads.state(7))
        assertEquals(EpisodeDownloadState.NOT_DOWNLOADED, downloads.state(8))
    }

    @Test
    fun `an episode opened while the others are being deleted stays`() {
        listOf(7, 8).forEach { id ->
            downloads.enqueue(entry(id))
            work.jobs.getValue(id).finish(episodeId = id)
        }
        var open: Int? = null
        // Whichever goes first, the listener opens the other one right after it.
        downloads.removeAllButOpen {
            open ?: null.also { open = listOf(7, 8).firstOrNull { id -> downloads.localUriIfReady(id) == null }?.let { 15 - it } }
            open
        }
        assertEquals(1, downloads.completedEpisodes().size)
        assertEquals(open, downloads.completedEpisodes().single().episodeId)
    }

    @Test
    fun `sign-out removes files, parts and records`() {
        downloads.enqueue(entry())
        val job = work.jobs.getValue(7)
        val part = EpisodeTransfer.partOf(job.destination).apply { writeBytes(ByteArray(3)) }
        downloads.clearAll()
        assertFalse(part.exists())
        assertTrue(work.jobs.isEmpty())
        assertEquals(EpisodeDownloadState.NOT_DOWNLOADED, downloads.state(7))
    }
}
