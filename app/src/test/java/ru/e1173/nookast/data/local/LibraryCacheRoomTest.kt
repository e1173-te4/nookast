package ru.e1173.nookast.data.local

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.test.runTest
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
import ru.e1173.nookast.data.remote.PodcastEpisodeProgress

/** Library cache rules of plan 3.5.8: RSS twins (N-03) and the full episode list (N-05). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LibraryCacheRoomTest {
    private lateinit var database: SyncDatabase
    private lateinit var cache: OfflinePodcastCacheRepository
    private val promoted = mutableListOf<Map<String, Int>>()

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), SyncDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        cache = OfflinePodcastCacheRepository(
            podcastDao = database.podcastDao(),
            offlineCacheDao = database.offlineCacheDao(),
            promoteDeferredIntents = { promoted += it; it.size },
        )
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun anRssTwinGoesOncePinePodsKnowsTheEpisode() = runTest {
        val key = rssEpisodeCacheKey(7, "guid-1", "https://cdn.example/1.mp3", "One", "2026-10-20")
        database.offlineCacheDao().upsertEpisodes(listOf(rssRow(key).copy(seasonNumber = 8, episodeNumber = 7)))

        // The feed answers 304 from now on; only PinePods learns about the episode.
        cache.replacePinePodsEpisodes(
            podcastId = 7,
            episodes = listOf(
                PodcastEpisodeProgress(
                    episodeId = 501,
                    title = "One",
                    publishedAt = "2026-10-20",
                    durationSeconds = 600,
                    listenedSeconds = 0.0,
                    completed = false,
                    mediaUrl = "https://cdn.example/1.mp3",
                ),
            ),
            refreshedAtEpochMs = 1_000,
        )

        val episodes = database.offlineCacheDao().getEpisodes(7)
        assertEquals("listed once", listOf(501), episodes.map { it.pinePodsEpisodeId })
        // The feed will not name them again, so they must not go with the twin (user, 24.12.2026).
        assertEquals("keeps the feed's numbers", listOf(8 to 7), episodes.map { it.seasonNumber to it.episodeNumber })
        assertEquals("intents move before the row goes", listOf(mapOf(key to 501)), promoted)
    }

    @Test
    fun theFullEpisodeListIsReadAgainOnlyWhenTheCountChangesOrADayPasses() = runTest {
        assertTrue(cache.isFullEpisodeListDue(7, 120, nowEpochMs = 0))
        cache.recordFullEpisodeList(7, 120, refreshedAtEpochMs = 0)

        assertFalse(cache.isFullEpisodeListDue(7, 120, nowEpochMs = 60 * 60_000L))
        assertTrue("a new episode", cache.isFullEpisodeListDue(7, 121, nowEpochMs = 60 * 60_000L))
        assertTrue("a day later", cache.isFullEpisodeListDue(7, 120, nowEpochMs = FULL_EPISODE_LIST_TTL_MS))
    }

    /**
     * A library refresh that brings nothing new writes nothing (refresh GC storm, BL-046): every
     * write woke the table's observers, which re-read thousands of rows. Rows keep the refresh time
     * of the write that last changed them, so an untouched row still has the first one.
     */
    @Test
    fun anUnchangedRefreshLeavesTheEpisodeRowsAlone() = runTest {
        val dao = database.offlineCacheDao()
        val episodes = (1..3).map { id -> pinePodsProgress(id) }
        cache.replacePinePodsEpisodes(7, episodes, refreshedAtEpochMs = 1_000)
        // The feed's merge adds the guid and the numbers to a PinePods row and lists an RSS-only one.
        val merged = dao.getEpisodes(7).map { row ->
            if (row.pinePodsEpisodeId == 1) row.copy(guid = "guid-1", seasonNumber = 2, episodeNumber = 5, refreshedAtEpochMs = 1_500) else row
        } + rssRow(rssEpisodeCacheKey(7, "guid-9", "https://cdn.example/9.mp3", "Nine", "2026-10-20"))
            .copy(guid = "guid-9", title = "Nine", mediaUrl = "https://cdn.example/9.mp3", refreshedAtEpochMs = 1_500)
        dao.replaceRssEpisodes(7, merged)

        // The next refresh: the same server list and the same feed.
        cache.replacePinePodsEpisodes(7, episodes, refreshedAtEpochMs = 2_000)
        dao.replaceRssEpisodes(7, merged.map { it.copy(refreshedAtEpochMs = 2_500) })

        val rows = dao.getEpisodes(7).associateBy { it.cacheKey }
        assertEquals(listOf(1_500L, 1_000L, 1_000L, 1_500L), rows.values.sortedBy { it.cacheKey }.map { it.refreshedAtEpochMs })
        val first = rows.getValue(pinePodsEpisodeCacheKey(1))
        assertEquals("the guid stays between the two passes", "guid-1", first.guid)
        assertEquals(2 to 5, first.seasonNumber to first.episodeNumber)

        // Progress from the server and a vanished RSS item still land.
        cache.replacePinePodsEpisodes(7, listOf(pinePodsProgress(1).copy(listenedSeconds = 90.0), pinePodsProgress(2)), refreshedAtEpochMs = 3_000)
        dao.replaceRssEpisodes(7, dao.getEpisodes(7).filter { it.pinePodsEpisodeId != null })
        val after = dao.getEpisodes(7).sortedBy { it.cacheKey }
        assertEquals(listOf(1, 2), after.map { it.pinePodsEpisodeId })
        assertEquals(listOf(90.0, 0.0), after.map { it.listenedSeconds })
        assertEquals(listOf(3_000L, 1_000L), after.map { it.refreshedAtEpochMs })
        assertEquals("guid-1", after.first().guid)
    }

    /**
     * Lists longer than Android 11 SQLite takes bound variables at once (999) go in parts, and the
     * parts add up to the whole. The host SQLite allows far more variables, so the limit itself is
     * not enforced here: this checks that splitting loses and repeats nothing.
     */
    @Test
    fun aLongListIsReplacedAndTrimmedInChunks() = runTest {
        val dao = database.offlineCacheDao()
        cache.replacePinePodsEpisodes(7, (1..2_400).map(::pinePodsProgress), refreshedAtEpochMs = 1_000)
        cache.replacePinePodsEpisodes(7, (1..2_400 step 2).map(::pinePodsProgress), refreshedAtEpochMs = 2_000)
        dao.upsertEpisodesKeepingNumbers(7, (1..2_400 step 2).map { pinePodsProgress(it).toCacheEntity(7, 3_000) })

        val rows = dao.getEpisodes(7)
        assertEquals(1_200, rows.size)
        assertTrue(rows.all { it.pinePodsEpisodeId!! % 2 == 1 && it.refreshedAtEpochMs == 1_000L })
        assertEquals(1_200, dao.episodesByPinePodsIds((1..2_400).toList()).size)
        dao.deleteRssTwins(rows.map { it.cacheKey })
        assertEquals("PinePods rows are never twins", 1_200, dao.getEpisodes(7).size)
    }

    private fun pinePodsProgress(id: Int) = PodcastEpisodeProgress(
        episodeId = id,
        title = "Episode $id",
        publishedAt = "2026-10-20T08:00:00",
        durationSeconds = 600,
        listenedSeconds = 0.0,
        completed = false,
        mediaUrl = "https://cdn.example/$id.mp3",
    )

    private fun rssRow(key: String) = PodcastEpisodeCacheEntity(
        cacheKey = key,
        podcastId = 7,
        pinePodsEpisodeId = null,
        guid = "guid-1",
        source = PodcastCacheSource.RSS,
        title = "One",
        description = "",
        publishedAt = "2026-10-20",
        durationSeconds = 600,
        listenedSeconds = 0.0,
        completed = false,
        podcastName = "Podcast",
        artworkUrl = "",
        mediaUrl = "https://cdn.example/1.mp3",
        downloaded = false,
        refreshedAtEpochMs = 0,
    )
}
