package ru.e1173.nookast.data.stats

import java.time.DayOfWeek
import java.time.LocalDate

/** A weekday of «Programme»: its podcasts, or why it has none. */
data class ProgrammeDay(
    val day: DayOfWeek,
    val main: PodcastHabit? = null,
    val second: PodcastHabit? = null,
    /** Hardly anything is listened to on this weekday. */
    val quiet: Boolean = false,
) {
    val mainDays: Int get() = main?.weekdays?.get(day.value - 1) ?: 0

    /** At least half of the podcast's days fall on this weekday: worth a line of its own. */
    val explained: Boolean get() = main != null && mainDays * 2 >= main.days
}

/** The seven days, Monday first; empty while no weekday has a podcast of its own. */
fun HomeStats.programme(): List<ProgrammeDay> {
    val days = DayOfWeek.entries.map { day ->
        val index = day.value - 1
        val regular = habits.filter { it.weekdays[index] >= HABIT_DAYS }
            .sortedWith(compareByDescending<PodcastHabit> { it.weekdays[index].toDouble() / it.days }.thenByDescending { it.weekdays[index] }.thenBy { it.name })
        val main = regular.firstOrNull()?.takeIf { it.weekdays[index] * 3 >= it.days }
        val found = ProgrammeDay(day, main)
        when {
            main == null -> found.copy(quiet = weekdayDays[index] * 3 * 7 < weekdayDays.sum())
            found.explained -> found
            else -> found.copy(second = regular.getOrNull(1))
        }
    }
    return if (days.any { it.main != null }) days else emptyList()
}

/**
 * The podcasts to try on a free day, today's first. Every device orders them alike, and one that
 * was started leaves without moving the others.
 */
fun HomeStats.trials(today: LocalDate): List<UntouchedPodcast> =
    untouched.sortedWith(compareBy({ mix(today.toEpochDay(), it.podcastId) }, { it.podcastId }))

private fun mix(day: Long, id: Int): Long {
    var x = day * 1_000_003L + id
    x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
    x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
    return x xor (x ushr 31)
}

/** «Find of the day»: one phrase a day. */
sealed interface DayFind {
    data class EnoughUntil(val year: Int) : DayFind
    data class LongUnheard(val podcast: String, val lastDay: LocalDate) : DayFind
    data class NeverOpened(val podcasts: Int) : DayFind
    data class Fresh(val podcast: String) : DayFind
    data class Waited(val wait: LongWait) : DayFind
    data class Busiest(val day: BusiestDay) : DayFind
}

/**
 * The date picks among those with enough data, so the same phrase does not stay two days while there
 * is another. Nothing is remembered on the device. [inLibrary] keeps podcasts the user has left out of «Long time no hear».
 */
fun HomeStats.findOfDay(today: LocalDate, inLibrary: (String) -> Boolean): DayFind? {
    val unheard = habits.filter { it.episodes >= UNHEARD_EPISODES && !it.lastDay.isAfter(today.minusDays(UNHEARD_DAYS)) && inLibrary(it.name) }
    val finds = listOfNotNull(
        enoughUntil(today)?.let(DayFind::EnoughUntil),
        unheard.firstOrNull()?.let { DayFind.LongUnheard(it.name, it.lastDay) },
        longWait?.let(DayFind::Waited),
        untouched.size.takeIf { it >= UNTOUCHED_PODCASTS }?.let(DayFind::NeverOpened),
        freshPodcast?.takeIf(inLibrary)?.let(DayFind::Fresh),
        busiestDay?.let(DayFind::Busiest),
    )
    if (finds.isEmpty()) return null
    val find = finds[today.toEpochDay().mod(finds.size)]
    if (find !is DayFind.LongUnheard) return find
    // Another podcast each time the phrase comes round.
    return unheard[(today.toEpochDay() / finds.size).mod(unheard.size)].let { DayFind.LongUnheard(it.name, it.lastDay) }
}

/** The year the unheard episodes run out at the present pace; null when it is this one or beyond a lifetime. */
internal fun HomeStats.enoughUntil(today: LocalDate): Int? {
    val backlog = backlogSeconds ?: return null
    val pace = secondsPerDay?.takeIf { it > 0 } ?: return null
    val days = backlog / pace
    if (days > LIFETIME_DAYS) return null
    return today.plusDays(days).year.takeIf { it > today.year }
}

/** «Time receiver»: a column per year from the earliest to the current one. */
data class Receiver(
    val columns: List<ReceiverYear>,
    /** Chosen at first: the release year of the latest episode that is not this year's. */
    val start: Int,
    val oldShare: OldShare?,
) {
    val currentYear: Int get() = columns.last().year
}

data class ReceiverYear(val year: Int, val episodes: Int, val podcasts: List<String>)

/** How much of the listening came out before this year, in the words of the phrase. */
enum class OldShare(internal val from: Double) {
    ALMOST_ALL(0.90), MOST(0.71), TWO_THIRDS(0.62), OVER_HALF(0.55), HALF(0.45), ALMOST_HALF(0.38), THIRD(0.29), QUARTER(0.20)
}

/** Null while the episodes come from fewer than three years. */
fun HomeStats.receiver(today: LocalDate): Receiver? {
    val known = years.filter { it.year <= today.year && it.episodes > 0 }
    if (known.size < RECEIVER_YEARS) return null
    val byYear = known.associateBy { it.year }
    val columns = (known.minOf { it.year }..today.year).map { year ->
        ReceiverYear(year, byYear[year]?.episodes ?: 0, byYear[year]?.podcasts.orEmpty())
    }
    val old = known.filter { it.year < today.year }
    val share = old.sumOf { it.episodes }.toDouble() / known.sumOf { it.episodes }
    return Receiver(columns, old.maxBy { it.lastListenedAt }.year, OldShare.entries.firstOrNull { share >= it.from })
}

/** «Total airtime», in whole hours. */
data class Airtime(
    val hours: Long,
    /** Null without an import: then the total stands alone. */
    val own: Long?,
    val since: LocalDate?,
) {
    val imported: Long get() = hours - (own ?: hours)
}

/** Null until there is an hour of listening. */
fun HomeStats.airtime(): Airtime? {
    val hours = listenedMinutes / 60
    if (hours <= 0) return null
    val own = (ownSeconds / 3600).takeIf { imported && it < hours }
    return Airtime(hours, own, userSince)
}

private const val HABIT_DAYS = 4
private const val UNHEARD_EPISODES = 8
private const val UNHEARD_DAYS = 60L
private const val UNTOUCHED_PODCASTS = 3
private const val RECEIVER_YEARS = 3
private const val LIFETIME_DAYS = 36_525L
