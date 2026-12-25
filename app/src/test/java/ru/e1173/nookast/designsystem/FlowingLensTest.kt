package ru.e1173.nookast.designsystem

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowingLensTest {
    private val room = Size(346f, 57f)

    private fun lens(front: Float, tail: Float): Rect = flowingLens(room, 4, front, tail, Size(80f, 47f), 2f)

    @Test
    fun `at rest the lens covers its own place`() {
        val at = lens(1f, 1f)
        assertEquals(80f, at.width, 0.01f)
        assertEquals(47f, at.height, 0.01f)
        assertEquals(room.width / 4f * 1.5f, at.center.x, 0.01f)
    }

    @Test
    fun `on its way it lies from the front back to the tail and is thinner`() {
        val at = lens(front = 2f, tail = 1f)
        assertEquals(lens(2f, 2f).right, at.right, 0.01f)
        assertTrue(at.left < lens(2f, 2f).left && at.left >= lens(1f, 1f).left)
        assertTrue(at.height < 47f)
        val back = lens(front = 1f, tail = 2f)
        assertEquals(lens(1f, 1f).left, back.left, 0.01f)
        assertTrue(back.right > lens(1f, 1f).right)
    }

    @Test
    fun `a way across the whole bar never lights the whole bar`() {
        assertTrue(lens(front = 3f, tail = 0f).width < room.width / 2f + 10f)
    }

    @Test
    fun `a spring that overshoots stays inside the bar`() {
        for ((front, tail) in listOf(-0.3f to 0f, 3.4f to 3f, -0.2f to 0.4f)) {
            val at = lens(front, tail)
            assertTrue("$at", at.left >= 2f - 0.01f && at.right <= room.width - 2f + 0.01f)
        }
    }

    @Test
    fun `the drop grows without a jump`() {
        var before = lens(1f, 1f)
        for (step in 1..200) {
            val at = lens(front = 1f + step / 100f, tail = 1f)
            assertTrue(at.right >= before.right && at.right - before.right < 1.5f)
            assertTrue(kotlin.math.abs(at.left - before.left) < 1.5f)
            before = at
        }
    }
}
