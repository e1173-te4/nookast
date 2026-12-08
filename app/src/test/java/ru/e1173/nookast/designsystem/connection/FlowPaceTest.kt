package ru.e1173.nookast.designsystem.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The couriers speed up with the download softly and never flicker (wish of 22.11.2026). */
class FlowPaceTest {
    @Test
    fun `pace starts at one, grows with bandwidth and stays under the cap`() {
        assertEquals(1f, flowPace(0f), 0f)
        assertEquals(1f, flowPace(-3f), 0f)
        assertEquals(1f, flowPace(Float.NaN), 0f)
        var last = 1f
        for (mbps in listOf(.5f, 1f, 2f, 5f, 10f, 50f, 500f, 10_000f)) {
            val p = flowPace(mbps)
            assertTrue("pace($mbps)=$p must grow", p >= last)
            assertTrue("pace($mbps)=$p must stay under $MAX_FLOW_PACE", p <= MAX_FLOW_PACE)
            last = p
        }
        assertEquals(MAX_FLOW_PACE, flowPace(10_000f), .001f)
    }

    @Test
    fun `a jump in bandwidth eases in over a few seconds`() {
        var p = 1f
        val frame = 1f / 60f
        repeat(6) { p = easePace(p, MAX_FLOW_PACE, frame) }
        assertTrue("after 0.1 s the pace $p must have moved only a little", p < 1.1f)
        repeat(60 * 5) { p = easePace(p, MAX_FLOW_PACE, frame) }
        assertEquals(MAX_FLOW_PACE, p, .02f)
    }

    @Test
    fun `a long frame counts as a quarter of a second`() {
        assertEquals(easePace(1f, MAX_FLOW_PACE, .25f), easePace(1f, MAX_FLOW_PACE, 5f), 0f)
        assertEquals(1f, easePace(1f, MAX_FLOW_PACE, -1f), 0f)
    }

    @Test
    fun `couriers grow in slot by slot and the first never leaves`() {
        assertEquals(1f, courierPresence(1f, 0), 0f)
        assertEquals(0f, courierPresence(1f, 1), 0f)
        assertEquals(0f, courierPresence(1f, 2), 0f)
        assertEquals(1f, courierPresence(MAX_FLOW_PACE, 2), 0f)
        // A small change of pace changes presence a little: nobody pops in or out.
        var pace = 1f
        while (pace < MAX_FLOW_PACE) {
            val next = pace + .01f
            for (slot in 0 until COURIER_SLOTS) {
                val step = kotlin.math.abs(courierPresence(next, slot) - courierPresence(pace, slot))
                assertTrue("slot $slot jumped by $step at pace $pace", step < .05f)
            }
            pace = next
        }
    }
}
