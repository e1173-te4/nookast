package ru.e1173.nookast.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import ru.e1173.nookast.core.sync.HiddenEpisodes
import ru.e1173.nookast.core.sync.keepsHiddenEpisodes

/** What the lists leave out and where the menu item has a place (BL-071, DEC-090). */
class HiddenEpisodesUiTest {
    private fun ui(available: Boolean = true, hidden: Set<Int> = emptySet(), queued: Set<Int> = emptySet(), saved: Set<Int> = emptySet(), current: Int? = null) =
        HiddenEpisodesUi(HiddenEpisodes(available, hidden), queued, saved, current)

    @Test
    fun `an episode queued or in the player stays in sight`() {
        assertEquals(setOf(3), ui(hidden = setOf(1, 2, 3), queued = setOf(1), current = 2).ids)
    }

    @Test
    fun `the playing, saved and RSS-only episodes have no hide item`() {
        val ui = ui(saved = setOf(2), current = 1)
        assertNull(ui.onHide(1))
        assertNull(ui.onHide(2))
        assertNull(ui.onHide(-5))
        assertNotNull(ui.onHide(3))
        assertNull(ui(available = false).onHide(3))
    }

    @Test
    fun `a hidden episode can only be returned, saved or not`() {
        val ui = ui(hidden = setOf(1), saved = setOf(1))
        assertNull(ui.onHide(1))
        assertNotNull(ui.onRestore(1))
        assertNull(ui.onRestore(2))
    }

    @Test
    fun `the Feed keeps its length`() {
        assertEquals(listOf(1, 2, 3), listOf(1, 2, 3, 4, 5).takeOrdinary(2, setOf(2)) { it })
        assertEquals(listOf(1, 2), listOf(1, 2).takeOrdinary(5, setOf(2)) { it })
    }

    @Test
    fun `the picked episode plays without the other hidden ones`() {
        assertEquals(listOf(1, 3), listOf(1, 2, 3).playable(setOf(2, 3), picked = 3) { it })
    }

    @Test
    fun `labels came with 0_9_3`() {
        assertEquals(
            listOf(false, false, false, true, true, true, true),
            listOf(null, "", "0.9.2", "0.9.3", "v0.9.3-rc1", "0.10.0", "1.0").map(::keepsHiddenEpisodes),
        )
    }
}
