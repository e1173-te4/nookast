package ru.e1173.nookast.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameLogTest {
    private val lines = mutableListOf<String>()
    private var counters = PerfCounters.Snapshot()
    private val log = FrameLog(counters = { counters }, emit = { lines += it })

    private fun frame(atMs: Long, screen: String = "Podcasts-GRID", totalMs: Long = 8, mainMs: Long = 4, renderMs: Long = 3) =
        log.frame(atMs, FrameLog.Screen(screen, counters), totalMs * MS, mainMs * MS, renderMs * MS, dropped = 0)

    @Test
    fun `smooth frames make one line per visit and none per second`() {
        repeat(180) { frame(it * 16L) }
        assertTrue(lines.isEmpty())

        log.flush()

        assertEquals(1, lines.size)
        assertTrue(lines.single(), lines.single().startsWith("screen=Podcasts-GRID visit frames=180 >16=0 >32=0 max=8 main=4/4 render=3/3 lost=0 "))
    }

    @Test
    fun `a second with a slow frame is written when the next second starts`() {
        frame(0)
        frame(100, totalMs = 90, mainMs = 70)
        frame(1_200)

        assertEquals(1, lines.size)
        assertTrue(lines.single(), lines.single().startsWith("screen=Podcasts-GRID second frames=2 >16=1 >32=1 max=90 main=37/70 "))
    }

    @Test
    fun `leaving a screen writes what was gathered there`() {
        frame(0)
        counters = PerfCounters.Snapshot(coverDisk = 5, coverNetwork = 2, coverDecodeNs = 40 * MS, listUpdates = 3, gc = 1)
        frame(16, screen = "Feed")

        assertEquals(1, lines.size)
        assertTrue(lines.single(), lines.single().startsWith("screen=Podcasts-GRID visit frames=1 "))
        assertTrue(lines.single(), lines.single().endsWith("art mem/disk/net=0/5/2 large=0 check=0 decode=40 list=3 gc=1/0"))
    }

    @Test
    fun `slow seconds are limited so a trip keeps its other records`() {
        repeat(40) { frame(it * FrameLog.SECOND_MS, totalMs = 50) }

        assertEquals(FrameLog.SLOW_LINES_PER_VISIT, lines.size)
    }

    @Test
    fun `a long visit is written in pieces`() {
        frame(0)
        frame(FrameLog.VISIT_MS)

        assertEquals(1, lines.size)
        assertTrue(lines.single().contains("visit frames=1 "))
    }

    private companion object {
        const val MS = 1_000_000L
    }
}
