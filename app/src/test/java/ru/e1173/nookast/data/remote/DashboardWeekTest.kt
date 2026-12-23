package ru.e1173.nookast.data.remote

import android.app.Application
import java.time.LocalDateTime
import java.time.ZoneId
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.auth.AuthSession

/** Where «Your week» takes its days from (BL-072): the history, then the listening journal. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DashboardWeekTest {
    private val session = AuthSession("https://example.test", 1, "key")
    private val moscow = ZoneId.of("Europe/Moscow")
    private val asked = mutableListOf<String>()

    /** What the server answers; `daily` is ISO date to seconds, days without listening left out. */
    private var daily = emptyMap<String, Int>()
    private var since: String? = "2026-12-21"
    private var serverZone = "Europe/Moscow"
    private var journalBroken = false
    private var history = """{"data":[{"listendate":"2026-12-28T09:00:00","listenduration":700,"podcastname":"Old"}]}"""

    private val client = DashboardClient(
        OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val path = url.encodedPath.removePrefix("/api/data/").substringBefore('/')
            asked += path + (url.queryParameter("start")?.let { " $it..${url.queryParameter("end")}" } ?: "")
            val (code, body) = when (path) {
                "listening_report" -> if (journalBroken) 500 to "{}" else 200 to report()
                "home_overview" -> 200 to """{"weekly_stats":{"seconds_listened":111,"episodes_completed":9}}"""
                "user_history" -> 200 to history
                "get_playlists" -> 200 to """{"playlists":[]}"""
                else -> 200 to """{"saved_episodes":[],"total":0}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("")
                .code(code).body(body.toResponseBody()).build()
        }.build(),
    )

    private fun report(): String {
        val days = daily.entries.joinToString(",") { """{"date":"${it.key}","seconds":${it.value}}""" }
        val first = since?.let { "\"$it\"" } ?: "null"
        return """{"timezone":"$serverZone","recorded_since":$first,"finished":3,"seconds":1,"daily":[$days],
            "top_podcasts":[{"podcast_id":7,"name":"Journal Show","artwork":"art","seconds":1500,"episodes":2}]}"""
    }

    private fun at(local: String, zone: ZoneId = moscow) = LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()

    private fun week(
        now: String,
        version: String? = "0.9.3",
        cached: DashboardSnapshot? = null,
        zone: ZoneId = moscow,
    ): DashboardAnalytics {
        asked.clear()
        return client.fetch(session, cached, at(now, zone), version, zone).analytics
    }

    private fun seconds(analytics: DashboardAnalytics) = analytics.recentDays.map { it.listenSeconds }

    @Test
    fun `an empty week is seven silent days`() {
        history = """{"data":[]}"""
        val legacy = week("2026-12-25T12:00:00", version = "0.9.2")
        assertEquals(List(7) { 0L }, seconds(legacy))
        assertEquals("", legacy.weekPodcastName)

        val journal = week("2026-12-29T12:00:00")
        assertTrue(journal.fromJournal)
        assertEquals(List(7) { 0L }, seconds(journal))
        assertEquals("2026-12-23", journal.recentDays.first().label)
        assertEquals("2026-12-29", journal.recentDays.last().label)
    }

    @Test
    fun `one day of listening stands on its own day`() {
        daily = mapOf("2026-12-26" to 1800)
        val journal = week("2026-12-29T12:00:00")
        assertEquals(listOf(0L, 0L, 0L, 1800L, 0L, 0L, 0L), seconds(journal))
        assertEquals(3, journal.weeklyCompletedEpisodes)
        assertEquals("Journal Show", journal.weekPodcastName)
        assertEquals(7, journal.weekPodcastId)
        assertEquals(1500L, journal.weekPodcastSeconds)
    }

    @Test
    fun `the journal takes over after seven full days`() {
        daily = mapOf("2026-12-28" to 60)
        val before = week("2026-12-28T23:59:59")
        assertFalse(before.fromJournal)
        assertEquals("Old", before.weekPodcastName)
        assertEquals(9, before.weeklyCompletedEpisodes)
        assertTrue("user_history" in asked)

        val after = week("2026-12-29T00:00:00")
        assertTrue(after.fromJournal)
        assertEquals("Journal Show", after.weekPodcastName)
        assertEquals(3, after.weeklyCompletedEpisodes)
        // Only the numbers of the journal: the history and the overview are not asked.
        assertFalse("user_history" in asked)
        assertFalse("home_overview" in asked)
    }

    @Test
    fun `a server without a journal yet stays with the history`() {
        since = null
        assertFalse(week("2027-03-01T12:00:00").fromJournal)
    }

    @Test
    fun `PinePods 0_9_2 and an unknown version are never asked for the journal`() {
        for (version in listOf("0.9.2", null)) {
            val legacy = week("2027-01-10T12:00:00", version = version)
            assertFalse(legacy.fromJournal)
            assertTrue(asked.none { it.startsWith("listening_report") })
        }
    }

    @Test
    fun `midnight is the server user's, not the device's`() {
        // 00:30 on the 30th in Moscow is still the 29th in New York, the server user's zone.
        serverZone = "America/New_York"
        daily = mapOf("2026-12-29" to 600)
        val journal = week("2026-12-30T00:30:00")
        assertEquals("2026-12-29", journal.recentDays.last().label)
        assertEquals(600L, journal.recentDays.last().listenSeconds)
        assertEquals(
            listOf("listening_report 2026-12-24..2026-12-30", "listening_report 2026-12-23..2026-12-29"),
            asked.filter { it.startsWith("listening_report") },
        )
    }

    @Test
    fun `history days break at the device's midnight`() {
        // 20:59 and 21:01 UTC are on two sides of midnight in Moscow.
        history = """{"data":[{"listendate":"2026-12-24T21:01:00","listenduration":200,"podcastname":"A"},
            {"listendate":"2026-12-24T20:59:00","listenduration":100,"podcastname":"A"}]}"""
        val legacy = week("2026-12-25T12:00:00", version = "0.9.2")
        assertEquals(100L, legacy.recentDays[5].listenSeconds)
        assertEquals(200L, legacy.recentDays[6].listenSeconds)
    }

    @Test
    fun `a journal week is kept whole while the server cannot give the next one`() {
        daily = mapOf("2026-12-29" to 900)
        val first = client.fetch(session, null, at("2026-12-29T12:00:00"), "0.9.3", moscow)

        journalBroken = true
        val kept = week("2026-12-29T13:00:00", cached = first)
        assertEquals(first.analytics, kept)
        assertTrue(asked.none { it == "user_history" || it == "home_overview" })

        // Without such a week the history still serves.
        assertFalse(week("2026-12-29T13:00:00").fromJournal)
    }

    @Test
    fun `an old journal week gives way to the history`() {
        daily = mapOf("2026-12-29" to 900)
        val first = client.fetch(session, null, at("2026-12-29T12:00:00"), "0.9.3", moscow)
        journalBroken = true

        assertTrue(week("2026-12-30T12:00:00", cached = first).fromJournal)
        val later = week("2026-12-31T12:00:00", cached = first)
        assertFalse(later.fromJournal)
        assertEquals("2026-12-31", later.recentDays.last().label)
    }

    @Test
    fun `a cache of the previous version still opens`() {
        val old = """{"refreshed_at":5,"saved_count":1,"downloaded_count":2,"queue_count":3,"saved_ids":[4],
            "analytics":{"weekly_listen_seconds":60,"weekly_completed":2,"streak":4,"completion_rate":50.0,
            "top_podcasts":[{"name":"One","seconds":9}],"days":[{"label":"Monday","seconds":1}],
            "recent_days":[{"label":"2026-12-20","seconds":30}],"week_podcast":"One","week_podcast_seconds":30,
            "usual_hour":9,"pinepods_seconds":100,"pinepods_since":"2026-10-24"}}"""
        val restored = dashboardSnapshotFromCacheJson(old)
        assertNotNull(restored)
        assertEquals("One", restored!!.analytics.weekPodcastName)
        assertEquals(30L, restored.analytics.recentDays.single().listenSeconds)
        assertFalse(restored.analytics.fromJournal)
        assertNull(restored.analytics.weekPodcastId)
    }
}
