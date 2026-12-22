package ru.e1173.nookast.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BL-009: after a silent loss of the internet (the network stays VALIDATED) the pill kept «Direct»
 * until the next periodic probe, 6–66 s on the emulator (14.12.2026: 19 s and 46 s). A load that
 * brings no bytes is the player's own sign of it and asks for a check at once.
 */
class LoadStallWatchTest {

    @Test
    fun `a load that brings nothing for the stall time asks for one check`() {
        val watch = LoadStallWatch(stallMs = 8_000)
        assertFalse(watch.update(nowMs = 0, loading = true, bufferedPositionMs = 60_000))
        assertFalse(watch.update(nowMs = 7_999, loading = true, bufferedPositionMs = 60_000))
        assertTrue(watch.update(nowMs = 8_000, loading = true, bufferedPositionMs = 60_000))
        // One check per stall: the periodic probe takes over after it.
        assertFalse(watch.update(nowMs = 20_000, loading = true, bufferedPositionMs = 60_000))
    }

    @Test
    fun `bytes arriving, even slower than playback, are no stall`() {
        val watch = LoadStallWatch(stallMs = 8_000)
        var buffered = 60_000L
        for (t in 0L..30_000L step 500) {
            buffered += 100
            assertFalse("at $t", watch.update(nowMs = t, loading = true, bufferedPositionMs = buffered))
        }
    }

    @Test
    fun `a full buffer that does not load is no stall`() {
        val watch = LoadStallWatch(stallMs = 8_000)
        for (t in 0L..30_000L step 500) {
            assertFalse("at $t", watch.update(nowMs = t, loading = false, bufferedPositionMs = 600_000))
        }
    }

    @Test
    fun `loading that starts after a long idle counts its stall from the start of loading`() {
        val watch = LoadStallWatch(stallMs = 8_000)
        watch.update(nowMs = 0, loading = false, bufferedPositionMs = 600_000)
        assertFalse(watch.update(nowMs = 100_000, loading = true, bufferedPositionMs = 600_000))
        assertFalse(watch.update(nowMs = 107_999, loading = true, bufferedPositionMs = 600_000))
        assertTrue(watch.update(nowMs = 108_000, loading = true, bufferedPositionMs = 600_000))
    }

    @Test
    fun `growth after a stall arms the next one`() {
        val watch = LoadStallWatch(stallMs = 8_000)
        watch.update(nowMs = 0, loading = true, bufferedPositionMs = 60_000)
        assertTrue(watch.update(nowMs = 8_000, loading = true, bufferedPositionMs = 60_000))
        assertFalse(watch.update(nowMs = 9_000, loading = true, bufferedPositionMs = 70_000))
        assertTrue(watch.update(nowMs = 17_000, loading = true, bufferedPositionMs = 70_000))
    }

    @Test
    fun `a check that could not start is asked for again on the next update`() {
        val watch = LoadStallWatch(stallMs = 8_000)
        watch.update(nowMs = 0, loading = true, bufferedPositionMs = 60_000)
        assertTrue(watch.update(nowMs = 8_000, loading = true, bufferedPositionMs = 60_000))
        watch.askAgain()
        assertTrue(watch.update(nowMs = 8_500, loading = true, bufferedPositionMs = 60_000))
        assertFalse(watch.update(nowMs = 9_000, loading = true, bufferedPositionMs = 60_000))
    }

    @Test
    fun `a restart forgets the old buffer`() {
        val watch = LoadStallWatch(stallMs = 8_000)
        watch.update(nowMs = 0, loading = true, bufferedPositionMs = 60_000)
        watch.restart()
        // A seek back puts the buffered position lower: that is not growth, nor a stall yet.
        assertFalse(watch.update(nowMs = 7_000, loading = true, bufferedPositionMs = 10_000))
        assertFalse(watch.update(nowMs = 14_999, loading = true, bufferedPositionMs = 10_000))
        assertTrue(watch.update(nowMs = 15_000, loading = true, bufferedPositionMs = 10_000))
    }
}
