package ru.e1173.nookast.data.stats

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.data.local.DashboardCacheEntity
import ru.e1173.nookast.data.local.SyncDatabase
import ru.e1173.nookast.data.remote.QueueLoadException

/** What Home's statistics read from the server and how they are kept (BL-119). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HomeStatsClientTest {
    private val zone = ZoneId.of("Asia/Vladivostok")
    private val now = LocalDateTime.parse("2026-12-24T12:00:00")
    private val asked = mutableListOf<String>()

    private fun row(id: Int, date: String?, podcast: String = "Show") = JSONObject()
        .put("episodeid", id).put("listendate", date ?: JSONObject.NULL).put("listenduration", 60)
        .put("episodetitle", "E$id").put("episodepubdate", "2024-05-01T10:00:00").put("podcastname", podcast)
        .put("is_youtube", date == null)

    private fun fetch(history: List<JSONObject>, answers: Map<String, Pair<Int, String>> = emptyMap()): HomeStats {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            asked += "${chain.request().method} ${url.encodedPath}"
            val name = url.pathSegments.drop(2).first()
            val (code, body) = answers[name] ?: (
                200 to when (name) {
                    "user_history" -> {
                        val offset = url.queryParameter("offset")!!.toInt()
                        JSONObject().put("data", JSONArray(history.drop(offset).take(200))).put("total", history.size).toString()
                    }
                    "get_stats" -> """{"UserCreated":"2025-10-15T17:23:16.645441","TimeListened":600}"""
                    "get_extended_stats" -> """{"backlog_seconds":7200}"""
                    else -> """{"pods":[
                        {"podcastid":1,"podcastname":"Never","episodecount":3,"episodes_played":0},
                        {"podcastid":2,"podcastname":"Short","episodecount":2,"episodes_played":0},
                        {"podcastid":3,"podcastname":"Unknown","episodecount":9},
                        {"podcastid":4,"podcastname":" show ","episodecount":9,"episodes_played":0},
                        {"podcastid":5,"podcastname":"Played","episodecount":9,"episodes_played":2}]}"""
                }
                )
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()
        }.build()
        return HomeStatsClient(http).fetch(AuthSession("https://example.test", 7, "key"), now, zone)
    }

    @Test
    fun `an import over two pages is left out and only reading is done`() {
        // Three rows of the import's minute end the first page and three begin the second.
        val real = (1..197).map { row(it, LocalDateTime.parse("2026-12-20T00:00:00").minusHours(it.toLong()).toString()) }
        val import = (198..203).map { row(it, "2026-11-06T09:39:0${it % 10}", "Old") }
        val stats = fetch(real + import)
        assertEquals(197L * 60, stats.ownSeconds)
        assertEquals(listOf("Show"), stats.habits.map { it.name })
        assertTrue(stats.imported)
        assertEquals(600L, stats.listenedMinutes)
        assertEquals(7200L, stats.backlogSeconds)
        assertEquals(LocalDate.parse("2025-10-16"), stats.userSince)
        assertEquals(2, asked.count { "user_history" in it })
        assertTrue(asked.all { it.startsWith("GET ") })
    }

    @Test
    fun `a day is counted in the phone's zone`() {
        // 20:30 UTC on Wednesday is Thursday morning in Vladivostok.
        assertEquals(listOf(0, 0, 0, 1, 0, 0, 0), fetch(listOf(row(1, "2026-12-16T20:30:00"))).weekdayDays)
    }

    @Test
    fun `only a podcast known to be unplayed is offered`() {
        assertEquals(listOf(UntouchedPodcast(1, "Never")), fetch(listOf(row(1, "2026-12-16T20:30:00"))).untouched)
    }

    @Test
    fun `without the extras the rest is still told, without the history nothing is`() {
        val stats = fetch(listOf(row(1, null)), mapOf("get_extended_stats" to (404 to ""), "return_pods_extra" to (500 to "")))
        assertNull(stats.backlogSeconds)
        assertTrue(stats.untouched.isEmpty())
        assertEquals(60L, stats.ownSeconds)
        assertThrows(QueueLoadException::class.java) { fetch(emptyList(), mapOf("user_history" to (500 to ""))) }
        assertThrows(QueueLoadException::class.java) { fetch(emptyList(), mapOf("return_pods_extra" to (401 to ""))) }
    }

    @Test
    fun `the statistics are kept beside the dashboard, not over it`() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SyncDatabase::class.java).allowMainThreadQueries().build()
        try {
            val store = HomeStatsStore(database.dashboardDao())
            assertNull(store.observe().first())
            database.dashboardDao().upsert(DashboardCacheEntity(payloadJson = "{}", refreshedAtEpochMs = 1))
            val full = StoredHomeStats(
                "account",
                HomeStats(
                    weekdayDays = listOf(1, 2, 3, 4, 5, 6, 7),
                    habits = listOf(PodcastHabit("Show", listOf(1, 0, 0, 4, 0, 0, 0), 9, LocalDate.parse("2026-12-01"), 42)),
                    years = listOf(ReleaseYear(2024, 3, listOf("Show", "Other"), now)),
                    listenedMinutes = 600, ownSeconds = 60, imported = true, userSince = LocalDate.parse("2025-10-15"),
                    backlogSeconds = 5, secondsPerDay = 6, untouched = listOf(UntouchedPodcast(1, "Never")),
                    freshPodcast = "Show", longWait = LongWait("E", "Show", 4), busiestDay = BusiestDay(LocalDate.parse("2026-11-01"), 6),
                ),
                5L,
            )
            store.save(full)
            assertEquals(full, store.observe().first())
            assertEquals("{}", database.dashboardDao().observe().first()!!.payloadJson)
            val empty = StoredHomeStats("account", HomeStats(), 6L)
            assertEquals(empty, homeStatsFromJson(empty.toJson(), 6L))
            assertNull(homeStatsFromJson("{\"version\":0}", 1L))
        } finally {
            database.close()
        }
    }
}
