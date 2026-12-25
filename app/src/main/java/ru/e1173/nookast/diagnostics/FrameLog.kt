package ru.e1173.nookast.diagnostics

/**
 * Turns frame timings into a few journal lines (BL-102): one per screen visit, and one for a second
 * that had a slow frame, at most [SLOW_LINES_PER_VISIT] of those, so a trip's key and controller
 * records are not pushed out of the journal. A visit longer than [VISIT_MS] is cut into pieces.
 *
 * Lines name the screen only: no titles, identifiers or addresses. Not thread safe: one caller.
 */
internal class FrameLog(
    private val counters: () -> PerfCounters.Snapshot,
    private val emit: (String) -> Unit,
) {
    /** A screen by name, with the counters taken as it came up: loads start before its first frame. */
    class Screen(val name: String, val entry: PerfCounters.Snapshot)

    private var screen = Screen("", PerfCounters.Snapshot())
    private val visit = Stats()
    private val second = Stats()
    private var slowLines = 0

    fun frame(nowMs: Long, screen: Screen, totalNs: Long, mainNs: Long, renderNs: Long, dropped: Int) {
        var from: PerfCounters.Snapshot? = null
        if (screen.name != this.screen.name) {
            flush(screen.entry)
            this.screen = screen
            from = screen.entry
        } else if (visit.frames > 0 && nowMs - visit.startMs >= VISIT_MS) {
            flush()
        }
        if (second.frames > 0 && nowMs - second.startMs >= SECOND_MS) closeSecond(counters())
        if (visit.frames == 0) visit.start(nowMs, from ?: counters())
        if (second.frames == 0) second.start(nowMs, from ?: counters())
        visit.add(totalNs, mainNs, renderNs, dropped)
        second.add(totalNs, mainNs, renderNs, dropped)
    }

    /** Writes what is gathered: the screen changed or recording stopped. */
    fun flush(until: PerfCounters.Snapshot = counters()) {
        closeSecond(until)
        if (visit.frames > 0) emit("screen=${screen.name} visit ${visit.line(until)}")
        visit.clear()
        slowLines = 0
    }

    private fun closeSecond(until: PerfCounters.Snapshot) {
        if (second.slow32 > 0 && slowLines < SLOW_LINES_PER_VISIT) {
            slowLines++
            emit("screen=${screen.name} second ${second.line(until)}")
        }
        second.clear()
    }

    private class Stats {
        var startMs = 0L
        var frames = 0
        var slow16 = 0
        var slow32 = 0
        private var longestNs = 0L
        private var mainNs = 0L
        private var renderNs = 0L
        private var longestMainNs = 0L
        private var longestRenderNs = 0L
        private var dropped = 0
        private var from = PerfCounters.Snapshot()

        fun start(nowMs: Long, counters: PerfCounters.Snapshot) {
            startMs = nowMs
            from = counters
        }

        fun add(total: Long, main: Long, render: Long, droppedReports: Int) {
            frames++
            if (total > SLOW_16_NS) slow16++
            if (total > SLOW_32_NS) slow32++
            longestNs = maxOf(longestNs, total)
            mainNs += main
            renderNs += render
            longestMainNs = maxOf(longestMainNs, main)
            longestRenderNs = maxOf(longestRenderNs, render)
            dropped += droppedReports
        }

        fun line(now: PerfCounters.Snapshot): String {
            val count = frames.coerceAtLeast(1)
            return "frames=$frames >16=$slow16 >32=$slow32 max=${ms(longestNs)} " +
                "main=${ms(mainNs / count)}/${ms(longestMainNs)} render=${ms(renderNs / count)}/${ms(longestRenderNs)} " +
                "lost=$dropped ${now.since(from)}"
        }

        fun clear() {
            frames = 0
            slow16 = 0
            slow32 = 0
            longestNs = 0
            mainNs = 0
            renderNs = 0
            longestMainNs = 0
            longestRenderNs = 0
            dropped = 0
        }

        private fun ms(ns: Long) = (ns + 500_000) / 1_000_000
    }

    companion object {
        const val SECOND_MS = 1_000L
        const val VISIT_MS = 60_000L
        const val SLOW_LINES_PER_VISIT = 10
        private const val SLOW_16_NS = 16_700_000L
        private const val SLOW_32_NS = 33_400_000L
    }
}
