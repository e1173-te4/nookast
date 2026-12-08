package ru.e1173.nookast.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The thumb moves forward evenly while it plays (user, 7.12.2026: it stepped forward and back). */
class PositionSmootherTest {
    @Test
    fun controllerCorrectionsNeverMoveThePositionBack() {
        val smoother = PositionSmoother()
        // A MediaController estimate: by the clock, ahead by up to 400 ms until each session report
        // (every 3 s) pulls it back.
        var shown = smoother.next("7", 60_000, playing = true, speed = 1f, nowElapsedMs = 0)
        var previous = shown
        val steps = mutableListOf<Long>()
        for (tick in 1..40) {
            val now = tick * 500L
            val lead = (now % 3_000) * 400 / 3_000
            shown = smoother.next("7", 60_000 + now + lead - 200, playing = true, speed = 1f, nowElapsedMs = now)
            assertTrue("tick $tick went back: $previous → $shown", shown >= previous)
            steps += shown - previous
            previous = shown
        }
        // Even steps: none far from the 500 ms tick, unlike the raw estimate's 100 ms back-steps.
        assertTrue("uneven steps $steps", steps.drop(4).all { it in 250L..750L })
        // And it stays close to the player.
        assertTrue(kotlin.math.abs(shown - (60_000 + 20_000)) < 700)
    }

    @Test
    fun aStalledPlayerIsNotOverrunByMoreThanATick() {
        val smoother = PositionSmoother()
        smoother.next("7", 10_000, playing = true, speed = 1f, nowElapsedMs = 0)
        var shown = 0L
        for (tick in 1..20) shown = smoother.next("7", 10_000, playing = true, speed = 1f, nowElapsedMs = tick * 500L)
        assertTrue("ran ahead to $shown", shown in 10_000L..10_600L)
    }

    @Test
    fun speedScalesTheExpectedStep() {
        val smoother = PositionSmoother()
        smoother.next("7", 0, playing = true, speed = 2f, nowElapsedMs = 0)
        var shown = 0L
        for (tick in 1..10) shown = smoother.next("7", tick * 1_000L, playing = true, speed = 2f, nowElapsedMs = tick * 500L)
        assertEquals(10_000L, shown)
    }

    @Test
    fun aSeekBackIsTakenAtOnce() {
        val smoother = PositionSmoother()
        smoother.next("7", 100_000, playing = true, speed = 1f, nowElapsedMs = 0)
        smoother.next("7", 100_500, playing = true, speed = 1f, nowElapsedMs = 500)
        // Ten seconds back: wider than any estimate correction.
        assertEquals(90_900L, smoother.next("7", 90_900, playing = true, speed = 1f, nowElapsedMs = 1_000))
    }

    @Test
    fun aShortSeekBackIsTakenAfterReset() {
        val smoother = PositionSmoother()
        smoother.next("7", 100_000, playing = true, speed = 1f, nowElapsedMs = 0)
        smoother.reset()
        assertEquals(99_000L, smoother.next("7", 99_000, playing = true, speed = 1f, nowElapsedMs = 500))
    }

    @Test
    fun anotherItemStartsFromItsOwnPosition() {
        val smoother = PositionSmoother()
        smoother.next("7", 100_000, playing = true, speed = 1f, nowElapsedMs = 0)
        assertEquals(1_200L, smoother.next("8", 1_200, playing = true, speed = 1f, nowElapsedMs = 500))
    }

    @Test
    fun whilePausedThePlayerPositionIsShownAsItIs() {
        val smoother = PositionSmoother()
        smoother.next("7", 100_000, playing = true, speed = 1f, nowElapsedMs = 0)
        smoother.next("7", 100_600, playing = true, speed = 1f, nowElapsedMs = 500)
        assertEquals(100_450L, smoother.next("7", 100_450, playing = false, speed = 1f, nowElapsedMs = 600))
        assertEquals(100_450L, smoother.next("7", 100_450, playing = false, speed = 1f, nowElapsedMs = 5_000))
    }
}
