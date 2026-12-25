package ru.e1173.nookast.data.stats

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** One row of the server's history: an episode and the last time it was listened to, in the phone's zone. */
data class HistoryListen(
    val episodeId: Int,
    val podcast: String,
    val title: String,
    /** The server's own minute, UTC: rows of one import share it. */
    val serverMinute: String,
    /** Null for videos: the server keeps no date for them. */
    val at: LocalDateTime?,
    val publishedAt: LocalDateTime?,
    val seconds: Long,
    val video: Boolean = false,
)

/** What the server says about the whole account, next to the history. */
data class AccountTotals(
    val listenedMinutes: Long = 0,
    val userSince: LocalDate? = null,
    /** Null when the server is too old to count it. */
    val backlogSeconds: Long? = null,
    /** Podcasts the server has never seen played; empty when it did not say. */
    val untouched: List<UntouchedPodcast> = emptyList(),
)

data class UntouchedPodcast(val podcastId: Int, val name: String)

/**
 * The statistics of Home (BL-119), folded once a day out of the account's history. It holds counts, not
 * choices: what is shown today is picked from the date when it is drawn, so a yesterday's copy stays right.
 */
data class HomeStats(
    /** Days with listening by weekday, Monday first. */
    val weekdayDays: List<Int> = List(7) { 0 },
    val habits: List<PodcastHabit> = emptyList(),
    val years: List<ReleaseYear> = emptyList(),
    val listenedMinutes: Long = 0,
    /** Listened to in PinePods itself, without the import. */
    val ownSeconds: Long = 0,
    val imported: Boolean = false,
    val userSince: LocalDate? = null,
    val backlogSeconds: Long? = null,
    /** Null while there are fewer than [PACE_MIN_DAYS] days to judge by. */
    val secondsPerDay: Long? = null,
    val untouched: List<UntouchedPodcast> = emptyList(),
    /** The podcast whose episodes are started within a day of their release. */
    val freshPodcast: String? = null,
    val longWait: LongWait? = null,
    val busiestDay: BusiestDay? = null,
)

/** How a podcast was listened to over the year. */
data class PodcastHabit(
    val name: String,
    /** Different days it was listened to, by weekday, Monday first. */
    val weekdays: List<Int>,
    val episodes: Int,
    val lastDay: LocalDate,
    val lastEpisodeId: Int,
) {
    val days: Int get() = weekdays.sum()
}

data class ReleaseYear(
    val year: Int,
    val episodes: Int,
    val podcasts: List<String>,
    val lastListenedAt: LocalDateTime,
)

data class LongWait(val title: String, val podcast: String, val years: Int)

data class BusiestDay(val date: LocalDate, val podcasts: Int)

/**
 * The history without what was not listened to here: five or more rows in one minute are an import or
 * a bulk mark (DEC-044). Pages are joined first, for an import spans several of them, and a row that
 * slid to the next page while it was read counts once.
 */
internal fun withoutImport(history: List<HistoryListen>): List<HistoryListen> {
    val rows = history.distinctBy { it.episodeId to it.video }
    val bursts = rows.filter { it.at != null }.groupingBy { it.serverMinute }.eachCount().filterValues { it >= IMPORT_BURST }.keys
    return rows.filter { it.at == null || it.serverMinute !in bursts }
}

fun homeStats(history: List<HistoryListen>, totals: AccountTotals, now: LocalDateTime): HomeStats {
    val today = now.toLocalDate()
    val real = withoutImport(history)
    // A video has no date, so it takes part in the total only.
    val dated = real.mapNotNull { row -> row.at?.takeIf { !row.video && !it.toLocalDate().isAfter(today) }?.let { row to it } }
    val year = dated.filter { (_, at) -> !at.toLocalDate().isBefore(today.minusDays(YEAR_DAYS)) }
    val named = year.filter { (row, _) -> row.podcast.isNotBlank() }

    val habits = named.groupBy { (row, _) -> row.podcast }.map { (name, rows) ->
        val (last, lastAt) = rows.maxBy { (_, at) -> at }
        PodcastHabit(
            name = name,
            weekdays = byWeekday(rows.map { (_, at) -> at.toLocalDate() }),
            episodes = rows.size,
            lastDay = lastAt.toLocalDate(),
            lastEpisodeId = last.episodeId,
        )
    }.sortedBy { it.name }

    return HomeStats(
        weekdayDays = byWeekday(year.map { (_, at) -> at.toLocalDate() }),
        habits = habits,
        years = releaseYears(named, today),
        listenedMinutes = totals.listenedMinutes.coerceAtLeast(0),
        ownSeconds = real.sumOf { it.seconds.coerceAtLeast(0) },
        imported = real.size < history.distinctBy { it.episodeId to it.video }.size,
        userSince = totals.userSince,
        backlogSeconds = totals.backlogSeconds,
        secondsPerDay = pace(dated, today),
        untouched = totals.untouched.sortedBy { it.podcastId },
        freshPodcast = freshPodcast(named),
        longWait = longWait(named, today),
        busiestDay = named.groupBy { (_, at) -> at.toLocalDate() }
            .map { (date, rows) -> BusiestDay(date, rows.distinctBy { (row, _) -> row.podcast }.size) }
            .filter { it.podcasts >= BUSY_PODCASTS }
            .maxWithOrNull(compareBy({ it.podcasts }, { it.date })),
    )
}

private fun byWeekday(days: List<LocalDate>): List<Int> {
    val counts = days.distinct().groupingBy { it.dayOfWeek.value }.eachCount()
    return (1..7).map { counts[it] ?: 0 }
}

private fun releaseYears(rows: List<Pair<HistoryListen, LocalDateTime>>, today: LocalDate): List<ReleaseYear> =
    rows.mapNotNull { (row, at) ->
        // A feed without dates gives 1970 and a careless one a year to come: neither is a release year.
        row.publishedAt?.year?.takeIf { it in FIRST_YEAR..today.year }?.let { Triple(it, row, at) }
    }.groupBy { it.first }.map { (year, group) ->
        val names = group.groupBy { it.second.podcast }.entries
            .sortedWith(compareByDescending<Map.Entry<String, List<Triple<Int, HistoryListen, LocalDateTime>>>> { it.value.size }.thenBy { it.key })
            .map { it.key }
        ReleaseYear(year, group.size, names.take(2), group.maxOf { it.third })
    }.sortedBy { it.year }

/** Listening per day over the last 28 to 90 days, whatever part of them the account has. */
private fun pace(rows: List<Pair<HistoryListen, LocalDateTime>>, today: LocalDate): Long? {
    val first = rows.minOfOrNull { (_, at) -> at.toLocalDate() } ?: return null
    val days = (ChronoUnit.DAYS.between(first, today) + 1).coerceAtMost(PACE_MAX_DAYS)
    if (days < PACE_MIN_DAYS) return null
    return rows.filter { (_, at) -> at.toLocalDate().isAfter(today.minusDays(days)) }.sumOf { (row, _) -> row.seconds.coerceAtLeast(0) } / days
}

private fun freshPodcast(rows: List<Pair<HistoryListen, LocalDateTime>>): String? =
    rows.groupBy { (row, _) -> row.podcast }.mapNotNull { (name, group) ->
        val hours = group.mapNotNull { (row, at) -> row.publishedAt?.let { ChronoUnit.HOURS.between(it, at) } }.filter { it >= 0 }.sorted()
        val median = hours.getOrNull(hours.size / 2) ?: return@mapNotNull null
        if (hours.size >= FRESH_EPISODES && median < 24) name to median else null
    }.minWithOrNull(compareBy({ it.second }, { it.first }))?.first

private fun longWait(rows: List<Pair<HistoryListen, LocalDateTime>>, today: LocalDate): LongWait? =
    rows.filter { (row, at) -> row.title.isNotBlank() && at.toLocalDate().isAfter(today.minusDays(WAIT_RECENT_DAYS)) }
        .mapNotNull { (row, at) ->
            val published = row.publishedAt?.takeIf { it.year >= FIRST_YEAR } ?: return@mapNotNull null
            row to (ChronoUnit.DAYS.between(published, at))
        }
        .maxWithOrNull(compareBy({ it.second }, { it.first.episodeId }))
        ?.let { (row, days) -> LongWait(row.title, row.podcast, (days / 365.25).toInt()) }
        ?.takeIf { it.years >= WAIT_YEARS }

private const val IMPORT_BURST = 5
private const val YEAR_DAYS = 365L
private const val PACE_MIN_DAYS = 28L
private const val PACE_MAX_DAYS = 90L
private const val FIRST_YEAR = 1971
private const val FRESH_EPISODES = 5
private const val WAIT_RECENT_DAYS = 60L
private const val WAIT_YEARS = 3
private const val BUSY_PODCASTS = 5
