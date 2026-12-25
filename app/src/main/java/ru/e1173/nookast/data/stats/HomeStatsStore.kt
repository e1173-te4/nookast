package ru.e1173.nookast.data.stats

import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import ru.e1173.nookast.core.network.optText
import ru.e1173.nookast.data.local.DashboardCacheEntity
import ru.e1173.nookast.data.local.DashboardDao

/** The statistics of one account and when they were folded. */
data class StoredHomeStats(val account: String, val stats: HomeStats, val refreshedAtEpochMs: Long)

/** Home's statistics in the second row of `dashboard_cache`: it leaves with the account, like the first. */
class HomeStatsStore(private val dao: DashboardDao) {
    fun observe(): Flow<StoredHomeStats?> = dao.observeStats().distinctUntilChanged().map { row ->
        row?.let { homeStatsFromJson(it.payloadJson, it.refreshedAtEpochMs) }
    }

    suspend fun save(stored: StoredHomeStats) = dao.upsert(
        DashboardCacheEntity(
            singletonId = DashboardCacheEntity.STATS_ID,
            payloadJson = stored.toJson(),
            refreshedAtEpochMs = stored.refreshedAtEpochMs,
        ),
    )
}

internal fun StoredHomeStats.toJson(): String = JSONObject()
    .put("version", VERSION)
    .put("account", account)
    .put("weekdays", JSONArray(stats.weekdayDays))
    .put(
        "habits",
        JSONArray(
            stats.habits.map {
                JSONObject().put("name", it.name).put("weekdays", JSONArray(it.weekdays)).put("episodes", it.episodes)
                    .put("last_day", it.lastDay.toString()).put("last_episode", it.lastEpisodeId)
            },
        ),
    )
    .put(
        "years",
        JSONArray(
            stats.years.map {
                JSONObject().put("year", it.year).put("episodes", it.episodes).put("podcasts", JSONArray(it.podcasts))
                    .put("last_listened", it.lastListenedAt.toString())
            },
        ),
    )
    .put("minutes", stats.listenedMinutes)
    .put("own_seconds", stats.ownSeconds)
    .put("imported", stats.imported)
    // JSONObject.put drops a key whose value is null.
    .put("since", stats.userSince?.toString())
    .put("backlog_seconds", stats.backlogSeconds)
    .put("seconds_per_day", stats.secondsPerDay)
    .put("untouched", JSONArray(stats.untouched.map { JSONObject().put("id", it.podcastId).put("name", it.name) }))
    .put("fresh_podcast", stats.freshPodcast)
    .put("long_wait", stats.longWait?.let { JSONObject().put("title", it.title).put("podcast", it.podcast).put("years", it.years) })
    .put("busiest_day", stats.busiestDay?.let { JSONObject().put("date", it.date.toString()).put("podcasts", it.podcasts) })
    .toString()

/** Null for another version or a damaged row: the statistics are then folded again. */
internal fun homeStatsFromJson(value: String, refreshedAtEpochMs: Long): StoredHomeStats? = runCatching {
    val root = JSONObject(value)
    if (root.getInt("version") != VERSION) return null
    StoredHomeStats(
        account = root.getString("account"),
        refreshedAtEpochMs = refreshedAtEpochMs,
        stats = HomeStats(
            weekdayDays = root.getJSONArray("weekdays").ints(),
            habits = root.getJSONArray("habits").objects().map {
                PodcastHabit(it.getString("name"), it.getJSONArray("weekdays").ints(), it.getInt("episodes"), LocalDate.parse(it.getString("last_day")), it.getInt("last_episode"))
            },
            years = root.getJSONArray("years").objects().map {
                val names = it.getJSONArray("podcasts")
                ReleaseYear(it.getInt("year"), it.getInt("episodes"), (0 until names.length()).map(names::getString), LocalDateTime.parse(it.getString("last_listened")))
            },
            listenedMinutes = root.getLong("minutes"),
            ownSeconds = root.getLong("own_seconds"),
            imported = root.getBoolean("imported"),
            userSince = root.optText("since").takeIf(String::isNotEmpty)?.let(LocalDate::parse),
            backlogSeconds = root.optionalLong("backlog_seconds"),
            secondsPerDay = root.optionalLong("seconds_per_day"),
            untouched = root.getJSONArray("untouched").objects().map { UntouchedPodcast(it.getInt("id"), it.getString("name")) },
            freshPodcast = root.optText("fresh_podcast").takeIf(String::isNotEmpty),
            longWait = root.optJSONObject("long_wait")?.let { LongWait(it.getString("title"), it.getString("podcast"), it.getInt("years")) },
            busiestDay = root.optJSONObject("busiest_day")?.let { BusiestDay(LocalDate.parse(it.getString("date")), it.getInt("podcasts")) },
        ),
    ).takeIf { stored -> stored.stats.weekdayDays.size == 7 && stored.stats.habits.all { it.weekdays.size == 7 } }
}.getOrNull()

private fun JSONObject.optionalLong(name: String): Long? = if (has(name)) getLong(name) else null

private fun JSONArray.ints(): List<Int> = (0 until length()).map(::getInt)

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)

private const val VERSION = 1
