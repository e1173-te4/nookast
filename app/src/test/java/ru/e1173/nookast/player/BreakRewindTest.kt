package ru.e1173.nookast.player

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ru.e1173.nookast.core.sync.ListenedRow
import ru.e1173.nookast.core.sync.ObservedAt
import ru.e1173.nookast.core.sync.SyncClock

/** The rewind after a break of more than a day (BL-120, docs/SYNC.md §5.10a, S107…S114). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BreakRewindTest {
    private val twoDays = 48 * HOUR
    private val start = BreakStart(startMs = 600_000, localPlaceMs = 600_000, serverPlaceMs = 600_000, localAgeMs = twoDays, serverAgeMs = twoDays, rewindMs = 30_000)

    // --- The decision ---

    @Test
    fun `after more than a day the episode goes on earlier`() {
        assertEquals(StartReadAction.Rewind(toMs = 570_000, byMs = 30_000), rewindAfterBreak(StartReadAction.None, start))
    }

    @Test
    fun `a day or less, or the setting off, changes nothing`() {
        assertEquals(StartReadAction.None, rewindAfterBreak(StartReadAction.None, start.copy(localAgeMs = BREAK_MS)))
        assertEquals(StartReadAction.None, rewindAfterBreak(StartReadAction.None, start.copy(rewindMs = 0)))
    }

    @Test
    fun `listened yesterday on another device is no break`() {
        assertEquals(StartReadAction.None, rewindAfterBreak(StartReadAction.None, start.copy(serverAgeMs = 20 * HOUR)))
    }

    @Test
    fun `without the server's time this device's own decides`() {
        assertEquals(StartReadAction.Rewind(570_000, 30_000), rewindAfterBreak(StartReadAction.None, start.copy(serverPlaceMs = null, serverAgeMs = null)))
        assertEquals(StartReadAction.None, rewindAfterBreak(StartReadAction.None, start.copy(localAgeMs = null, serverAgeMs = null)))
        assertEquals(StartReadAction.Rewind(570_000, 30_000), rewindAfterBreak(StartReadAction.None, start.copy(localAgeMs = null, localPlaceMs = null)))
    }

    @Test
    fun `another device's place comes first, then the rewind, in one jump`() {
        val jump = StartReadAction.Jump(toMs = 2_400_000, fromMs = 601_000)
        assertEquals(
            StartReadAction.Jump(toMs = 2_370_000, fromMs = 601_000, serverMs = 2_400_000),
            rewindAfterBreak(jump, start.copy(serverPlaceMs = 2_400_000)),
        )
        assertEquals("heard there yesterday", jump, rewindAfterBreak(jump, start.copy(serverPlaceMs = 2_400_000, serverAgeMs = HOUR)))
        assertEquals("nobody knows when", jump, rewindAfterBreak(jump, start.copy(serverPlaceMs = 2_400_000, serverAgeMs = null)))
    }

    @Test
    fun `an offer stays the only message`() {
        val offer = StartReadAction.Offer(2_400_000)
        assertEquals(offer, rewindAfterBreak(offer, start.copy(serverPlaceMs = 2_400_000)))
    }

    @Test
    fun `a place the listener picked is played as picked`() {
        assertEquals(StartReadAction.None, rewindAfterBreak(StartReadAction.None, start.copy(startMs = 1_800_000)))
        assertEquals(StartReadAction.None, rewindAfterBreak(StartReadAction.None, start.copy(startMs = 60_000)))
        assertEquals("a minute before the place", StartReadAction.None, rewindAfterBreak(StartReadAction.None, start.copy(startMs = 540_000)))
        assertEquals("no place to compare with", StartReadAction.None, rewindAfterBreak(StartReadAction.None, start.copy(localPlaceMs = null, serverPlaceMs = null)))
    }

    @Test
    fun `playback stopped inside the rewound part goes on from there`() {
        assertEquals(StartReadAction.Rewind(550_000, 30_000), rewindAfterBreak(StartReadAction.None, start.copy(startMs = 580_000, leftByRewindMs = 600_000)))
        assertEquals("another place", StartReadAction.None, rewindAfterBreak(StartReadAction.None, start.copy(startMs = 60_000, leftByRewindMs = 600_000)))
    }

    /** The row and the server may be further than the player: "Go back" must not take them back (review of BL-120). */
    @Test
    fun `the rewind leaves the furthest known place`() {
        assertEquals("a second break inside the rewound part", 600_000L, placeLeft(fromMs = 578_000, earlierMs = 600_000, rowMs = 600_000))
        assertEquals("the server was slightly ahead", 612_000L, placeLeft(fromMs = 601_000, earlierMs = null, rowMs = 612_000))
        assertEquals(602_000L, placeLeft(fromMs = 602_000, earlierMs = null, rowMs = 600_000))
        assertEquals("a place far ahead is another matter", 602_000L, placeLeft(fromMs = 602_000, earlierMs = 2_400_000, rowMs = null))
        assertFalse(isSeekIntent(fromMs = 550_000, toMs = 578_000, rewoundFromMs = 600_000))
    }

    @Test
    fun `not before the chapter, the intro or the beginning`() {
        assertEquals(StartReadAction.Rewind(585_000, 15_000), rewindAfterBreak(StartReadAction.None, start, chapterStartsMs = listOf(0, 585_000, 900_000)))
        val near = start.copy(startMs = 40_000, localPlaceMs = 40_000, serverPlaceMs = 40_000)
        assertEquals(StartReadAction.Rewind(25_000, 15_000), rewindAfterBreak(StartReadAction.None, near.copy(introEndMs = 25_000)))
        assertEquals(StartReadAction.Rewind(0, 40_000), rewindAfterBreak(StartReadAction.None, near.copy(rewindMs = 120_000)))
    }

    @Test
    fun `a step too small to notice is not made`() {
        assertEquals(StartReadAction.None, rewindAfterBreak(StartReadAction.None, start, chapterStartsMs = listOf(597_000)))
        assertEquals(StartReadAction.None, rewindAfterBreak(StartReadAction.None, start, chapterStartsMs = listOf(600_000)))
    }

    // --- The control read after a rewind (S110) ---

    @Test
    fun `the place left by the rewind is not another device's`() {
        fun read(server: Long, resumedHere: Boolean = false) =
            decideStartRead(570_000, server, false, false, 1_000, 3_600_000, resumedHere, rewoundFromMs = 600_000)
        assertEquals(StartReadAction.None, read(600_000))
        assertEquals(StartReadAction.None, read(600_000, resumedHere = true))
        assertTrue(read(2_400_000) is StartReadAction.Jump)
    }

    // --- Seeks inside the rewound part (S111) ---

    @Test
    fun `a seek forward inside the rewound part is not a rewind for the server`() {
        assertFalse(isSeekIntent(fromMs = 575_000, toMs = 590_000, rewoundFromMs = 600_000))
        assertTrue("back is the listener's own", isSeekIntent(fromMs = 575_000, toMs = 565_000, rewoundFromMs = 600_000))
        assertTrue("past it", isSeekIntent(fromMs = 575_000, toMs = 605_000, rewoundFromMs = 600_000))
        assertTrue("the exact old place", isSeekIntent(fromMs = 575_000, toMs = 600_000, rewoundFromMs = 600_000))
        assertTrue(isSeekIntent(fromMs = 575_000, toMs = 590_000, rewoundFromMs = null))
    }

    // --- When it was heard ---

    private class Clock(var wall: Long = 1_793_000_000_000, var elapsed: Long = 1_000_000, var boot: Int = 1) : SyncClock {
        override fun elapsedRealtimeMs() = elapsed
        override fun wallTimeMs() = wall
        override fun bootCount() = boot
    }

    private val clock = Clock()
    private val preferences = RuntimeEnvironment.getApplication().getSharedPreferences("last_heard_test", Context.MODE_PRIVATE)
    private fun store() = LastHeardStore(preferences, clock)

    @Test
    fun `the time survives a restart and a changed date`() {
        store().mark("a", 1, rewoundFromMs = 600_000, placeMs = 575_000)
        clock.elapsed += 2 * HOUR
        clock.wall += 90 * 24 * HOUR
        assertEquals(2 * HOUR, store().ageMs("a", 1))
        assertEquals(600_000L, store().rewoundFromMs("a", 1))
        assertEquals(575_000L, store().placeMs("a", 1))
        assertNull("another account", store().ageMs("b", 1))
    }

    @Test
    fun `after a reboot the date is left, and one in the past is no break`() {
        store().mark("a", 1)
        clock.boot = 2
        clock.elapsed = 5
        clock.wall += twoDays
        assertEquals(twoDays, store().ageMs("a", 1))
        clock.wall -= 90 * 24 * HOUR
        assertEquals(0L, store().ageMs("a", 1))
    }

    @Test
    fun `the start counts from the latest of the own times`() {
        val touched = ObservedAt(clock.wall, clock.elapsed, clock.boot)
        clock.elapsed += twoDays
        clock.wall += twoDays
        assertEquals(twoDays, store().ageMs("a", 1, touched))
        store().mark("a", 1)
        assertEquals("a second start does not rewind again", 0L, store().ageMs("a", 1, touched))
    }

    /** The app put the other device's place here and wrote it to the row: nobody listened here (review of BL-120). */
    @Test
    fun `a place taken from the server counts from when it was heard there`() {
        store().markHeardElsewhere("a", 1, clock.wall - twoDays)
        val touched = ObservedAt(clock.wall, clock.elapsed, clock.boot)
        assertEquals(twoDays, store().ageMs("a", 1, touched))
        store().mark("a", 1)
        assertEquals(0L, store().ageMs("a", 1, touched))
    }

    @Test
    fun `old marks go, broken ones are unknown`() {
        val store = store()
        repeat(LastHeardStore.KEPT + 100) {
            clock.elapsed += 1_000
            clock.wall += 1_000
            store.mark("a", it + 1)
        }
        assertTrue(preferences.all.size <= LastHeardStore.KEPT + LastHeardStore.SPARE)
        assertEquals(0L, store.ageMs("a", LastHeardStore.KEPT + 100))
        assertNull("the oldest went first", store.ageMs("a", 1))
        preferences.edit { putString("a.500", "nonsense") }
        assertNull(store.ageMs("a", 500))
    }

    // --- The server's history ---

    private fun row(id: Int, at: Long) = ListenedRow(id, at, 10, false, "", "", "", "", null)

    @Test
    fun `an episode missing from the history was heard before its oldest row`() {
        val now = clock.wall
        val rows = listOf(row(1, now - HOUR), row(2, now - twoDays))
        assertEquals(HOUR, serverAgeMs(rows, setOf(1), now))
        assertEquals(twoDays, serverAgeMs(rows, setOf(9), now))
        assertNull("the page does not reach back a day", serverAgeMs(rows.take(1), setOf(9), now))
        assertNull(serverAgeMs(emptyList(), setOf(9), now))
        assertEquals("the server's clock is ahead", 0L, serverAgeMs(listOf(row(1, now + HOUR)), setOf(1), now))
    }

    // --- The setting and the message ---

    @Test
    fun `the setting is thirty seconds unless chosen otherwise`() {
        val settings = PlaybackPreferences(RuntimeEnvironment.getApplication())
        assertEquals(30, settings.rewindAfterBreakSeconds)
        settings.rewindAfterBreakSeconds = 0
        assertEquals(0, PlaybackPreferences(RuntimeEnvironment.getApplication()).rewindAfterBreakSeconds)
    }

    @Test
    fun `an outdated message cannot take a newer one away`() {
        val rewind = ControlReadEvents.publish("1", jumped = true, serverMs = 570_000, targetMs = 602_000, rewoundMs = 30_000)
        val offer = ControlReadEvents.publish("1", jumped = false, serverMs = 900_000, targetMs = 900_000)
        ControlReadEvents.consume(rewind)
        assertEquals(offer, ControlReadEvents.latest.value?.id)
        ControlReadEvents.consume(offer)
        assertNull(ControlReadEvents.latest.value)
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}
