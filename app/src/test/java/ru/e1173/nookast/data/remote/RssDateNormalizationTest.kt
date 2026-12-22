package ru.e1173.nookast.data.remote

import java.lang.management.ManagementFactory
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * [normalizeRssDate] runs only the parsers that can fit (refresh GC storm, BL-046). It must give
 * exactly what trying all three parsers in turn gave, and do it without the failed parses.
 */
class RssDateNormalizationTest {
    @Test
    fun everyFormGivesWhatTryingAllThreeParsersGave() {
        val samples = listOf(
            "", "   ", "Tue, 15 Dec 2026 21:00:00 GMT", "Tue, 15 Dec 2026 21:00:00 +0000",
            "15 Dec 2026 21:00:00 GMT", "5 Dec 2026 21:00:00 -0500", "Tue, 15 Dec 2026 21:00:00 PST",
            " Wed, 01 Jan 2025 00:00:00 +0300 ", "2026-12-15T21:00:00", "2026-12-15T21:00:00Z",
            "2026-12-15T21:00:00.123Z", "2026-12-15T21:00:00+03:00", "2026-12-15T21:00:00-05:00",
            "2026-12-15T21:00:00z", "2026-12-15", "2026-12-15 21:00:00", "2026-12-15T21:00",
            "2026-12-15T21:00Z", "2026-12-15T21:00:00+0300", "+12026-12-15T21:00:00Z",
            "-0001-12-15T21:00:00Z", "20261215T210000Z", "2026-13-45T99:00:00Z", "yesterday",
            "Dec 15, 2026", "15/12/2026", "1734296400", "Tue, 15 Dec 2026", "T2026-12-15",
            "2026-12-15T21:00:00 GMT", "2026-12-15T21:00:00+03:00[Europe/Moscow]",
        )
        samples.forEach { sample ->
            assertEquals("'$sample'", referenceNormalizeRssDate(sample), normalizeRssDate(sample))
        }
    }

    /**
     * A PinePods date without an offset failed all three parsers, and an RSS date failed the two ISO
     * ones first: each failure is an exception with its stack trace. The same dates now cost a small
     * share of what they did.
     */
    @Test
    fun commonDatesDoNotGoThroughFailedParses() {
        val pinePods = List(2_000) { "2026-12-%02dT21:%02d:00".format(it % 28 + 1, it % 60) }
        val rss = List(2_000) { "Tue, %02d Dec 2026 21:%02d:00 GMT".format(it % 28 + 1, it % 60) }
        // PinePods dates need no parse at all; an RSS date still pays for its own RFC 1123 parse.
        listOf(pinePods to 10.0, rss to 1.5).forEach { (dates, factor) ->
            // Warm up both, so class loading is not counted.
            dates.take(50).forEach { normalizeRssDate(it); referenceNormalizeRssDate(it) }
            val before = allocatedBytes { dates.forEach(::referenceNormalizeRssDate) }
            val after = allocatedBytes { dates.forEach(::normalizeRssDate) }
            assertTrue("${dates.first()}: $after bytes now, $before before", after * factor < before)
        }
    }

    /** The least of three runs, so a JIT or GC hiccup in one run does not decide the test. */
    private fun allocatedBytes(block: () -> Unit): Long {
        val threads = ManagementFactory.getThreadMXBean()
        // Per-thread allocation counts are a HotSpot extension; elsewhere the bound is not checked.
        assumeTrue(threads is com.sun.management.ThreadMXBean)
        threads as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().id
        return (1..3).minOf {
            val start = threads.getThreadAllocatedBytes(id)
            block()
            threads.getThreadAllocatedBytes(id) - start
        }
    }

    /** The implementation before BL-046: every parser in turn. */
    private fun referenceNormalizeRssDate(value: String): String {
        val raw = value.trim()
        if (raw.isBlank()) return ""
        val parsers = sequenceOf<() -> Instant>(
            { Instant.parse(raw) },
            { OffsetDateTime.parse(raw).toInstant() },
            { ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() },
        )
        parsers.forEach { parser ->
            try {
                return parser().toString()
            } catch (_: DateTimeParseException) {
                // Next.
            }
        }
        return raw
    }
}
