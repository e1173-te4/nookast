package ru.e1173.nookast.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/** The settings list's tiles (DP-3): a white glyph on them and the tile on its card, every theme and sky. */
class SettingsTileContrastTest {
    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance() + 0.05
        val lb = b.luminance() + 0.05
        return maxOf(la, lb).toDouble() / minOf(la, lb).toDouble()
    }

    @Test
    fun `the white glyph reads and the tile stands off its card`() {
        ThemePalette.entries.forEach { palette ->
            listOf(false, true).forEach { dark ->
                // The sky tints night palettes only; by day every mood gives the same colours.
                SkyMood.entries.forEach { mood ->
                    val colors = nookastColors(palette, dark).underSky(SkyState(mood, 1f))
                    val tile = colors.settingsTile
                    val glyph = contrast(Color.White, tile)
                    val card = contrast(tile, colors.surface.compositeOver(colors.background))
                    val name = "${if (dark) "dark" else "light"} $palette $mood"
                    println("$name glyph ${"%.2f".format(glyph)} card ${"%.2f".format(card)}")
                    // WCAG AA for a graphical object is 3:1 (SC 1.4.11). At night under a sky the light of
                    // skyOverlay() falls over the tile too and takes up to a fifth of the contrast, so
                    // the tile alone needs 3.75 there.
                    val floor = if (dark && mood != SkyMood.NONE) 3.75 else 3.0
                    assertTrue("$name glyph $glyph", glyph >= floor)
                    assertTrue("$name tile on card $card", card >= 1.3)
                    // BL-027: a tile mixed with the text or the background lost its colour (Signature 57 %, Beacon 36 %).
                    val colour = tile.chroma() / colors.tileBase.chroma()
                    assertTrue("$name tile keeps $colour of its base", colour >= 0.6f)
                    assertTrue("$name tile is grey: ${tile.chroma()}", tile.chroma() >= 0.08f)
                }
            }
        }
    }
}
