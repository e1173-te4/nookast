package ru.e1173.nookast.player

import android.app.Application
import androidx.room.Room
import java.io.IOException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import ru.e1173.nookast.data.local.OfflineCacheDao
import ru.e1173.nookast.data.local.OwnProgress
import ru.e1173.nookast.data.local.PodcastRefreshStateEntity
import ru.e1173.nookast.data.local.PodcastSubscriptionEntity
import ru.e1173.nookast.data.local.pinePodsPodcastRefreshKey
import ru.e1173.nookast.data.local.PodcastCacheSource
import ru.e1173.nookast.data.local.PodcastEpisodeCacheEntity
import ru.e1173.nookast.data.local.SyncDatabase
import ru.e1173.nookast.data.local.SyncStore
import ru.e1173.nookast.data.local.SyncV8
import ru.e1173.nookast.data.local.rssEpisodeCacheKey
import ru.e1173.nookast.data.local.rssLocalPlaybackId
import ru.e1173.nookast.sync.ProgressCause
import ru.e1173.nookast.sync.ProgressMutation
import ru.e1173.nookast.sync.QueueMutation

/** What the player reports reaches Room, wakes the sync only when it should and survives a failed write. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class PlaybackProgressWriterTest {
    private val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), SyncDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val store = SyncStore(database)
    private val errors = mutableListOf<Throwable>()
    private var woken = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, error -> errors += error })
    private val writer = PlaybackProgressWriter(store, database.offlineCacheDao(), scope) { woken++ }

    private val rssKey = rssEpisodeCacheKey(12, "guid", "", "Episode", "2026-10-18")

    @Before
    fun queueTheEpisode() = runBlocking<Unit> {
        database.offlineCacheDao().upsertEpisodes(listOf(episode("pinepods:42", 42), episode(rssKey, null)))
        store.enqueueQueueMutation(QueueMutation.Add(42, operationId = "add"), createdAtEpochMs = 1)
    }

    @After
    fun close() = database.close()

    private fun episode(key: String, id: Int?) = PodcastEpisodeCacheEntity(
        cacheKey = key,
        podcastId = 12,
        pinePodsEpisodeId = id,
        guid = "guid$id",
        source = if (id == null) PodcastCacheSource.RSS else PodcastCacheSource.PINEPODS,
        title = "Episode",
        description = "",
        publishedAt = "2026-10-18",
        durationSeconds = 120,
        listenedSeconds = 0.0,
        completed = false,
        podcastName = "Show",
        artworkUrl = "",
        mediaUrl = "https://example.test/$id.mp3",
        downloaded = false,
        refreshedAtEpochMs = 100,
    )

    private fun report(positionMs: Long, cause: ProgressCause, at: Long = positionMs) = runBlocking<Unit> {
        writer.write(ProgressMutation(42, positionMs, durationMs = 120_000, cause = cause, recordedAtEpochMs = at)).join()
    }

    private fun queued() = runBlocking { database.queueDao().getQueue().map { it.episodeId } }

    @Test
    fun `a tick is written but only a pause wakes the sync`() {
        report(10_000, ProgressCause.PERIODIC)
        assertEquals(10_000L, runBlocking { database.syncV8Dao().progress(42)!!.positionMs })
        assertEquals(0, woken)
        report(11_000, ProgressCause.PAUSE)
        assertEquals(1, woken)
    }

    @Test
    fun `completion takes the episode out of the queue once`() = runBlocking<Unit> {
        report(120_000, ProgressCause.COMPLETE)
        assertTrue(queued().isEmpty())
        // The user puts it back; the same end of the same listening must not take it away again.
        store.enqueueQueueMutation(QueueMutation.Add(42, operationId = "again"), createdAtEpochMs = 130_000)
        report(120_000, ProgressCause.COMPLETE, at = 131_000)
        assertEquals(listOf(42), queued())
        // A new listening ends in its own right.
        report(1_000, ProgressCause.SEEK, at = 140_000)
        report(120_000, ProgressCause.COMPLETE, at = 150_000)
        assertTrue(queued().isEmpty())
    }

    @Test
    fun `a completion the disk refused is written by the next one`() {
        val sql = database.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER full BEFORE INSERT ON queue_intents BEGIN SELECT RAISE(ABORT, 'disk full'); END")
        report(120_000, ProgressCause.COMPLETE)
        assertEquals(1, errors.size)
        assertEquals("nothing is half written", listOf(42), queued())
        assertEquals(0, woken)
        sql.execSQL("DROP TRIGGER full")
        report(120_000, ProgressCause.COMPLETE, at = 121_000)
        assertTrue(queued().isEmpty())
        assertEquals(1, woken)
    }

    @Test
    fun `an episode the server does not know waits under its feed key`() = runBlocking<Unit> {
        val id = rssLocalPlaybackId(rssKey)
        writer.writeRssOnly(id, 30_000, 120_000, ProgressCause.PERIODIC, nowEpochMs = 5).join()
        writer.writeRssOnly(id, 40_000, 120_000, ProgressCause.PAUSE, nowEpochMs = 6).join()
        assertEquals(40_000L, database.deferredEpisodeIntentDao().getForEpisode(rssKey).single().positionMs)
        writer.writeRssOnly(id - 1, 40_000, 120_000, ProgressCause.PAUSE, nowEpochMs = 7).join()
        assertEquals("an unknown id writes nothing", 1, database.deferredEpisodeIntentDao().pendingCount())
        assertTrue(errors.isEmpty())
    }

    @Test
    fun `an RSS-only episode is found by its player id until the cache drops it`() = runBlocking<Unit> {
        val dao: OfflineCacheDao = database.offlineCacheDao()
        val id = rssLocalPlaybackId(rssKey)
        repeat(2) { assertEquals(rssKey, dao.findRssOnlyEpisode(id)?.cacheKey) }
        assertNull(dao.findRssOnlyEpisode(42))
        database.openHelper.writableDatabase.execSQL("DELETE FROM podcast_episode_cache WHERE pinepods_episode_id IS NULL")
        assertNull("the remembered key does not outlive its row", dao.findRssOnlyEpisode(id))
    }

    @Test
    fun `own progress is told for the episodes of one podcast`() = runBlocking<Unit> {
        val dao: OfflineCacheDao = database.offlineCacheDao()
        assertTrue(dao.observeOwnProgress(12).first().isEmpty())
        report(120_000, ProgressCause.COMPLETE)
        assertEquals(listOf(OwnProgress(42, completed = true, started = true, newer = true)), dao.observeOwnProgress(12).first())
        // The server confirms the write: this device still knows better until the podcast is read again.
        val sql = database.openHelper.writableDatabase
        sql.execSQL("UPDATE playback_progress SET dirty = 0, completed = 0, position_ms = 0, updated_at_epoch_ms = 5000")
        fun readAt(time: Long) = PodcastRefreshStateEntity(pinePodsPodcastRefreshKey(12), 12, "", null, null, time, time, null)
        dao.upsertRefreshState(readAt(4_000))
        assertEquals(listOf(OwnProgress(42, completed = false, started = false, newer = true)), dao.observeOwnProgress(12).first())
        dao.upsertRefreshState(readAt(6_000))
        assertEquals(listOf(OwnProgress(42, completed = false, started = false, newer = false)), dao.observeOwnProgress(12).first())
        assertTrue(dao.observeOwnProgress(13).first().isEmpty())
    }

    @Test
    fun `a library is unread until every subscription was read once`() = runBlocking<Unit> {
        val dao: OfflineCacheDao = database.offlineCacheDao()
        fun podcast(id: Int) = PodcastSubscriptionEntity(id, "p$id", "", "", null, 0, "https://example.org/$id", "", null, "", 0L)
        fun read(id: Int) = PodcastRefreshStateEntity(pinePodsPodcastRefreshKey(id), id, "", null, null, 1, 1, null)
        database.openHelper.writableDatabase.execSQL("DELETE FROM podcast_subscriptions")
        assertFalse(dao.hasUnreadPodcast())
        database.podcastDao().replaceSubscriptions(listOf(podcast(1), podcast(12)))
        dao.upsertRefreshState(read(1))
        assertTrue("the first read broke off", dao.hasUnreadPodcast())
        dao.upsertRefreshState(read(12))
        assertFalse(dao.hasUnreadPodcast())
    }
}
