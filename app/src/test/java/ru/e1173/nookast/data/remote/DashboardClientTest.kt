package ru.e1173.nookast.data.remote

import android.app.Application
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.e1173.nookast.auth.AuthSession

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DashboardClientTest {
    private val client = DashboardClient()

    @Test
    fun parsesSmartPlaylistsAndSavedEpisodes() {
        val playlists = client.parsePlaylists(
            """
            {"playlists":[{
              "playlist_id": 3,
              "name": "Commute",
              "description": "Short episodes",
              "icon_name": "car",
              "episode_count": 14,
              "include_unplayed": true,
              "include_partially_played": true,
              "include_played": false,
              "max_duration": 2100
            }]}
            """.trimIndent(),
        )
        val saved = client.parseSavedEpisodes(
            """
            {"saved_episodes":[{
              "episodeid": 42,
              "podcastid": 9,
              "episodetitle": "Saved episode",
              "podcastname": "Test show",
              "episodeartwork": "https://image",
              "episodeurl": "https://audio",
              "episodeduration": 1800,
              "listenduration": 600,
              "completed": false,
              "downloaded": true
            }],"total":1}
            """.trimIndent(),
        )

        assertEquals("Commute", playlists.single().name)
        assertEquals(14, playlists.single().episodeCount)
        assertEquals(2100, playlists.single().maxDurationSeconds)
        assertEquals(42, saved.episodes.single().episodeId)
        assertEquals(600, saved.episodes.single().listenedSeconds)
        assertTrue(saved.episodes.single().downloadedOnServer)
        assertEquals(1, saved.total)
    }

    @Test
    fun dashboardCacheRoundTripPreservesOfflineSnapshot() {
        val snapshot = DashboardSnapshot(
            analytics = DashboardAnalytics(
                weeklyListenSeconds = 1200,
                weeklyCompletedEpisodes = 2,
                recentDays = listOf(DashboardDay("2026-12-29", 600)),
                weekPodcastName = "One",
                weekPodcastSeconds = 900,
                weekPodcastId = 1,
                weekPodcastArtworkUrl = "art",
                fromJournal = true,
            ),
            playlists = listOf(
                DashboardPlaylist(2, "Morning", "", "sun", 5, true, false, false, 24, null, 1800),
            ),
            savedEpisodes = listOf(
                DashboardEpisode(3, 1, "Episode", "One", "art", "audio", 100, 20, false, false),
            ),
            refreshedAtEpochMs = 12345,
        )

        val restored = dashboardSnapshotFromCacheJson(snapshot.toCacheJson())

        assertNotNull(restored)
        assertEquals(snapshot, restored)
    }

    @Test
    fun everySavedEpisodeIsKnownThoughOnlyTheLatestAreShown() {
        var brokenPage = false
        val asked = mutableListOf<Pair<Int, Int>>()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val answer = okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).message("")
            fun reply(code: Int, body: String) = answer.code(code).body(body.toResponseBody()).build()
            if ("/saved_episode_list/" !in url.encodedPath) return@addInterceptor reply(500, "{}")
            val limit = url.queryParameter("limit")!!.toInt()
            val offset = url.queryParameter("offset")!!.toInt()
            asked += limit to offset
            if (brokenPage && offset > 0) return@addInterceptor reply(500, "{}")
            val rows = (offset + 1..minOf(offset + limit, 230)).joinToString(",") {
                """{"episodeid":$it,"podcastid":9,"episodetitle":"E$it","podcastname":"P","episodeurl":"https://a/$it","is_youtube":${it == 7}}"""
            }
            reply(200, """{"saved_episodes":[$rows],"total":230}""")
        }.build()
        val session = AuthSession("https://example.test", 1, "key")

        val full = DashboardClient(http).fetch(session, null, 1, null)
        assertEquals((1..230).toSet() - 7, full.savedEpisodeIds)
        assertEquals(20, full.savedEpisodes.size)
        assertEquals(listOf(20 to 0, 200 to 20, 200 to 220), asked)
        assertEquals(full.savedEpisodeIds, dashboardSnapshotFromCacheJson(full.toCacheJson())?.savedEpisodeIds)

        brokenPage = true
        assertEquals("an unread page unsaves nothing", (1..230).toSet() - 7, DashboardClient(http).fetch(session, full, 2, null).savedEpisodeIds)
    }

    @Test
    fun recentHistorySkipsImportBurstsAndBucketsLocalDays() {
        val burst = (1..6).joinToString(",") { """{"listendate":"2026-10-24T09:39:17","listenduration":4000,"podcastname":"Old"}""" }
        val body = """{"data":[
            {"listendate":"2026-10-29T05:00:00","listenduration":1800,"podcastname":"A"},
            {"listendate":"2026-10-28T22:30:00","listenduration":600,"podcastname":"B"},
            {"listendate":"2026-10-27T05:10:00","listenduration":1200,"podcastname":"A"},
            $burst
        ],"total":9}"""
        val zone = java.time.ZoneId.of("Europe/Moscow")
        val result = parseRecentHistory(body, DashboardAnalytics(), java.time.LocalDate.of(2026, 10, 29), zone)
        assertEquals(7, result.recentDays.size)
        assertEquals("2026-10-29", result.recentDays[6].label)
        // 22:30 UTC on the 28th is 01:30 on the 29th in Moscow.
        assertEquals(2400L, result.recentDays[6].listenSeconds)
        assertEquals(1200L, result.recentDays[4].listenSeconds)
        assertEquals(0L, result.recentDays[1].listenSeconds) // the import burst on the 24th
        assertEquals("A", result.weekPodcastName)
        assertEquals(3000L, result.weekPodcastSeconds)
    }
}
