package ru.e1173.nookast.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The label dots and capsules read on the cards of every theme (BL-081). */
class NookLabelColorsTest {
    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f
        val lb = b.luminance() + 0.05f
        return maxOf(la, lb) / minOf(la, lb)
    }

    @Test
    fun `dots and names on capsules read in every theme`() {
        for (palette in ThemePalette.entries) for (dark in listOf(false, true)) {
            val colors = nookastColors(palette, dark)
            val card = colors.surface.compositeOver(colors.background)
            for (name in NookLabelColors.names) {
                val dot = contrast(NookLabelColors.of(name, dark), card)
                assertTrue("$palette dark=$dark $name dot $dot", dot >= 3f)
                val capsule = NookLabelColors.capsule(name, dark).compositeOver(card)
                val text = contrast(colors.textPrimary, capsule)
                assertTrue("$palette dark=$dark $name text $text", text >= 4.5f)
            }
        }
    }

    @Test
    fun `the nine colours of the server are known and any other is gray`() {
        assertEquals(setOf("blue", "green", "yellow", "orange", "red", "purple", "pink", "teal", "gray"), NookLabelColors.names)
        assertEquals(NookLabelColors.of("gray", true), NookLabelColors.of("magenta", true))
    }
}
