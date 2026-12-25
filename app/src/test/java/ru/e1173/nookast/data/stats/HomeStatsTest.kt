package ru.e1173.nookast.data.stats

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The arithmetic behind Home's statistics (BL-119). */
class HomeStatsTest {
    // A Thursday.
    private val now = LocalDateTime.parse("2026-12-24T12:00:00")
    private val today = now.toLocalDate()
    private var ids = 0

    private fun listen(
        podcast: String,
        at: LocalDateTime?,
        published: LocalDateTime? = at?.minusDays(10),
        seconds: Long = 3600,
        title: String = "Episode",
        id: Int = ++ids,
    ) = HistoryListen(id, podcast, title, at?.toString()?.take(16).orEmpty(), at, published, seconds, video = at == null)

    /** [count] weeks back, one episode on the given weekday of each. */
    private fun weekly(podcast: String, day: DayOfWeek, count: Int, hour: Int = 9): List<HistoryListen> {
        val last = today.minusDays(1).let { it.minusDays(((it.dayOfWeek.value - day.value) + 7L) % 7) }
        return (0 until count).map { listen(podcast, last.minusWeeks(it.toLong()).atTime(hour, 0)) }
    }

    private fun stats(history: List<HistoryListen>, totals: AccountTotals = AccountTotals()) = homeStats(history, totals, now)

    private fun day(stats: HomeStats, day: DayOfWeek) = stats.programme().first { it.day == day }

    @Test
    fun `an import is found across pages and a repeated row counts once`() {
        val minute = LocalDateTime.parse("2026-11-06T09:39:00")
        val import = (0 until 6).map { listen("Old", minute.plusSeconds(it.toLong())) }
        val real = listen("New", now.minusDays(1))
        // Three rows of the minute on each page: neither page alone looks like an import.
        val pages = listOf(real) + import.take(3) + import.take(1) + import.drop(3)
        val result = stats(pages, AccountTotals(listenedMinutes = 600))
        assertEquals(listOf("New"), result.habits.map { it.name })
        assertEquals(3600L, result.ownSeconds)
        assertTrue(result.imported)
        assertEquals(Airtime(10, 1, null), result.airtime())
        assertEquals(9L, result.airtime()!!.imported)
    }

    @Test
    fun `four episodes in a minute are listening, five are not`() {
        val minute = now.minusDays(3)
        assertEquals(4, withoutImport((1..4).map { listen("A", minute) }).size)
        assertEquals(0, withoutImport((1..5).map { listen("A", minute) }).size)
    }

    @Test
    fun `without an import the total stands alone`() {
        val airtime = stats(listOf(listen("A", now.minusDays(1))), AccountTotals(listenedMinutes = 6000)).airtime()!!
        assertEquals(100L, airtime.hours)
        assertNull(airtime.own)
        assertNull(stats(emptyList(), AccountTotals(listenedMinutes = 59)).airtime())
    }

    @Test
    fun `a video adds to the time and to nothing else`() {
        val result = stats(listOf(listen("Channel", null, seconds = 7200)))
        assertEquals(7200L, result.ownSeconds)
        assertTrue(result.habits.isEmpty())
        assertEquals(0, result.weekdayDays.sum())
        assertFalse(result.imported)
    }

    @Test
    fun `a podcast owns a weekday from four days and a third of its days`() {
        // 4 of 11 passes, 4 of 13 does not.
        val passes = weekly("A", DayOfWeek.TUESDAY, 4) + weekly("A", DayOfWeek.MONDAY, 3) + weekly("A", DayOfWeek.WEDNESDAY, 2) + weekly("A", DayOfWeek.FRIDAY, 2)
        assertEquals("A", day(stats(passes), DayOfWeek.TUESDAY).main?.name)
        assertFalse(day(stats(passes), DayOfWeek.TUESDAY).explained)
        val fails = passes + weekly("A", DayOfWeek.THURSDAY, 2) + weekly("B", DayOfWeek.SUNDAY, 4)
        assertNull(day(stats(fails), DayOfWeek.TUESDAY).main)
        assertTrue(stats(weekly("A", DayOfWeek.TUESDAY, 3)).programme().isEmpty())
    }

    @Test
    fun `several episodes on one day are one day`() {
        val sunday = LocalDate.parse("2026-12-20")
        val result = stats((8..12).map { listen("A", sunday.atTime(it, 0)) })
        assertEquals(1, result.habits.single().days)
        assertEquals(5, result.habits.single().episodes)
        assertEquals(1, result.weekdayDays[6])
    }

    @Test
    fun `half of the days gives a line and no neighbour, less gives a neighbour`() {
        val history = weekly("Half", DayOfWeek.WEDNESDAY, 10) + weekly("Half", DayOfWeek.MONDAY, 7) +
            weekly("Third", DayOfWeek.MONDAY, 5, hour = 11) + weekly("Third", DayOfWeek.FRIDAY, 6, hour = 11) +
            // 5 of 20 is no owner of Monday, yet a neighbour.
            weekly("Rare", DayOfWeek.MONDAY, 5, hour = 13) + weekly("Rare", DayOfWeek.SATURDAY, 8) + weekly("Rare", DayOfWeek.SUNDAY, 7)
        val result = stats(history)
        val wednesday = day(result, DayOfWeek.WEDNESDAY)
        assertTrue(wednesday.explained)
        assertEquals(10, wednesday.mainDays)
        assertEquals(17, wednesday.main!!.days)
        assertNull(wednesday.second)
        val monday = day(result, DayOfWeek.MONDAY)
        assertEquals("Third", monday.main?.name)
        assertEquals("Half", monday.second?.name)
    }

    @Test
    fun `a weekday far below the average is quiet`() {
        val history = weekly("A", DayOfWeek.MONDAY, 20) + weekly("B", DayOfWeek.SATURDAY, 1) + weekly("C", DayOfWeek.THURSDAY, 3) + weekly("D", DayOfWeek.THURSDAY, 3, 10)
        val result = stats(history)
        assertTrue(day(result, DayOfWeek.SATURDAY).quiet)
        val thursday = stats(history + (4..7).map { listen("E$it", today.minusWeeks(it.toLong()).atTime(9, 0)) })
        assertFalse(day(thursday, DayOfWeek.THURSDAY).quiet)
        assertNull(day(thursday, DayOfWeek.THURSDAY).main)
    }

    @Test
    fun `the year goes 365 days back`() {
        val inside = listen("In", today.minusDays(365).atTime(0, 5))
        val outside = listen("Out", today.minusDays(366).atTime(23, 55))
        assertEquals(listOf("In"), stats(listOf(inside, outside)).habits.map { it.name })
    }

    @Test
    fun `a trial podcast is the same everywhere and leaves without moving the rest`() {
        val all = (1..10).map { UntouchedPodcast(it, "P$it") }
        val order = HomeStats(untouched = all).trials(today)
        assertEquals(order, HomeStats(untouched = all.reversed()).trials(today))
        assertEquals(order.drop(1), HomeStats(untouched = all - order.first()).trials(today))
        assertTrue((0L..20L).map { HomeStats(untouched = all).trials(today.plusDays(it)).first() }.distinct().size > 3)
    }

    @Test
    fun `the receiver spans the years with silent ones between`() {
        fun year(year: Int, count: Int, last: Long, podcast: String = "P$year") =
            (0 until count).map { listen(podcast, now.minusDays(last + it).minusMinutes(it.toLong()), LocalDate.of(year, 5, 1).atStartOfDay()) }
        val history = year(2020, 2, last = 40) + year(2023, 1, last = 3) + year(2026, 3, last = 1) +
            // Not release years at all.
            year(1970, 1, last = 2) + year(2031, 1, last = 2)
        val receiver = stats(history).receiver(today)!!
        assertEquals((2020..2026).toList(), receiver.columns.map { it.year })
        assertEquals(listOf(2, 0, 0, 1, 0, 0, 3), receiver.columns.map { it.episodes })
        assertEquals(2023, receiver.start)
        assertEquals(OldShare.HALF, receiver.oldShare)
        assertNull(stats(year(2025, 2, 1) + year(2026, 2, 5)).receiver(today))
        // On New Year's Day the current year is there, still empty.
        assertEquals(2027, stats(history).receiver(LocalDate.of(2027, 1, 1))!!.currentYear)
    }

    @Test
    fun `a year names its two most heard podcasts and a small old share says nothing`() {
        val published = LocalDate.of(2026, 2, 1).atStartOfDay()
        val history = listOf("C", "B", "B", "A", "A", "A").mapIndexed { index, name -> listen(name, now.minusHours(index + 1L), published) } +
            (1..20).map { listen("A", now.minusHours(10L + it), published) } +
            listen("A", now.minusDays(2), LocalDate.of(2024, 1, 5).atStartOfDay()) + listen("A", now.minusDays(3), LocalDate.of(2025, 1, 5).atStartOfDay())
        val receiver = stats(history).receiver(today)!!
        assertEquals(listOf("A", "B"), receiver.columns.last().podcasts)
        assertNull(receiver.oldShare)
    }

    @Test
    fun `the backlog lasts by the present pace`() {
        // An hour a day for a hundred days: only the last ninety are judged.
        val history = (0L until 100L).map { listen("A", now.minusDays(it), seconds = if (it < 90) 3600 else 99_999) }
        val enough = stats(history, AccountTotals(backlogSeconds = 3600L * 365 * 12))
        assertEquals(3600L, enough.secondsPerDay)
        assertEquals(2038, enough.enoughUntil(today))
        assertNull(stats(history).enoughUntil(today))
        assertNull(stats(history, AccountTotals(backlogSeconds = 3600)).enoughUntil(today))
        assertNull(stats(history, AccountTotals(backlogSeconds = Long.MAX_VALUE / 2)).enoughUntil(today))
        assertNull(stats(history.take(27), AccountTotals(backlogSeconds = 3600L * 9999)).secondsPerDay)
    }

    @Test
    fun `each phrase has its threshold`() {
        val quiet = stats(listOf(listen("A", now.minusDays(1))))
        assertNull(quiet.findOfDay(today) { true })

        // Eight episodes, the last of them sixty days ago.
        val gone = (0 until 8).map { listen("Gone", today.minusDays(60L + it).atTime(9, 0)) }
        assertEquals(DayFind.LongUnheard("Gone", today.minusDays(60)), stats(gone).findOfDay(today) { true })
        assertNull(stats(gone).findOfDay(today) { false })
        assertNull(stats(gone.drop(1)).findOfDay(today) { true }?.takeIf { it is DayFind.LongUnheard })
        assertNull(stats(gone.dropLast(1)).findOfDay(today) { true })

        val waited = stats(listOf(listen("A", now.minusDays(1), now.minusYears(8).minusDays(20), title = "Late")))
        assertEquals(DayFind.Waited(LongWait("Late", "A", 8)), waited.findOfDay(today) { true })

        val fresh = stats((1L..5L).map { listen("News", now.minusDays(it), now.minusDays(it).minusHours(3)) })
        assertEquals(DayFind.Fresh("News"), fresh.findOfDay(today) { true })

        val busy = stats((1..5).map { listen("P$it", today.minusDays(4).atTime(8 + it, 0)) })
        assertEquals(DayFind.Busiest(BusiestDay(today.minusDays(4), 5)), busy.findOfDay(today) { true })

        val untouched = HomeStats(untouched = (1..3).map { UntouchedPodcast(it, "P$it") })
        assertEquals(DayFind.NeverOpened(3), untouched.findOfDay(today) { true })
    }

    @Test
    fun `phrases take turns by the date`() {
        val rich = HomeStats(
            untouched = (1..3).map { UntouchedPodcast(it, "P$it") },
            freshPodcast = "News",
            longWait = LongWait("Late", "A", 8),
            busiestDay = BusiestDay(today, 6),
        )
        assertEquals(rich.findOfDay(today) { true }, rich.findOfDay(today) { true })
        val days = (0L until 8L).map { rich.findOfDay(today.plusDays(it)) { true } }
        assertEquals(4, days.take(4).distinct().size)
        assertEquals(days.take(4), days.drop(4))
    }
}
