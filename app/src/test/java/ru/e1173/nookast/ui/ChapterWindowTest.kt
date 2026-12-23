package ru.e1173.nookast.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterWindowTest {
    @Test
    fun `a short list is shown whole`() {
        assertEquals(0..3, chapterWindow(4, 3))
    }

    @Test
    fun `two passed chapters stay before the current one`() {
        val shown = chapterWindow(44, 21)
        assertEquals(19, shown.first)
        assertEquals(6, shown.count())
    }

    @Test
    fun `the window stays inside the list at both ends`() {
        for (current in 0 until 44) {
            val shown = chapterWindow(44, current)
            assertTrue("$current $shown", current in shown && shown.first >= 0 && shown.last <= 43 && shown.count() == 6)
        }
    }
}
