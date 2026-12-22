package ru.e1173.nookast.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/** Design audit 11.11.2026, 1.2 and 1.1: measured contrasts of the tokens, every palette and sky. */
class AccentContrastTest {
    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance() + 0.05
        val lb = b.luminance() + 0.05
        return maxOf(la, lb).toDouble() / minOf(la, lb).toDouble()
    }

    private val skies = listOf(SkyMood.NONE, SkyMood.MORNING, SkyMood.WHITE_NIGHT, SkyMood.EVENING)

    @Test
    fun `the glyph on the accent fill reads in every night palette and under every sky`() {
        val report = StringBuilder()
        ThemePalette.entries.forEach { palette ->
            skies.forEach { mood ->
                val colors = nookastColors(palette, dark = true).underSky(SkyState(mood, 1f))
                val c = contrast(colors.onAccent, colors.accent)
                report.appendLine("dark $palette $mood ${"%.2f".format(c)}")
                assertTrue("dark $palette $mood: $c", c >= 4.5)
            }
        }
        println(report)
    }

    @Test
    fun `light outlines and labelled fills meet their thresholds`() {
        ThemePalette.entries.forEach { palette ->
            val colors = nookastColors(palette, dark = false)
            // The UI paints the surface over the background (Winter and Mint surfaces are translucent).
            val card = colors.surface.compositeOver(colors.background)
            val outline = colors.cardOutline.compositeOver(card)
            val outlineContrast = contrast(outline, card)
            assertTrue("light $palette outline $outlineContrast", outlineContrast in 1.12..1.35)
            val fillContrast = contrast(colors.onAccent, colors.accentFill)
            assertTrue("light $palette label on accentFill $fillContrast", fillContrast >= 4.5)
            println(
                "light $palette onAccent/accent ${"%.2f".format(contrast(colors.onAccent, colors.accent))}" +
                    " onAccent/accentStrong ${"%.2f".format(contrast(colors.onAccent, colors.accentStrong))}" +
                    " onAccent/accentFill ${"%.2f".format(fillContrast)}" +
                    " outline/surface ${"%.2f".format(contrast(outline, card))}",
            )
        }
    }

    /** BL-031: a plain mix with the amber left Winter 45 % of its chroma and Mint 67 %. */
    @Test
    fun `morning and evening warm the night accents without paling them`() {
        ThemePalette.entries.forEach { palette ->
            val base = nookastColors(palette, dark = true)
            listOf(SkyMood.MORNING, SkyMood.EVENING).forEach { mood ->
                listOf(0.3f, 0.7f, 1f).forEach { intensity ->
                    val shifted = base.underSky(SkyState(mood, intensity))
                    listOf(
                        base.accent to shifted.accent,
                        base.accentStrong to shifted.accentStrong,
                        base.accentFill to shifted.accentFill,
                        base.accentText to shifted.accentText,
                        base.trackFill to shifted.trackFill,
                    ).forEach { (before, after) ->
                        val kept = after.chroma() / before.chroma()
                        // On Air and the deep violet of Lavender are at the edge of sRGB, which holds less chroma at the new lightness.
                        val floor = if (before == base.accentStrong) 0.85f else 0.9f
                        assertTrue("dark $palette $mood $intensity keeps $kept of its chroma", kept >= floor)
                        val turn = Math.toDegrees(hueTurn(before.hue(), after.hue()).toDouble())
                        assertTrue("dark $palette $mood $intensity turns $turn°", kotlin.math.abs(turn) <= 12.0)
                        assertTrue("dark $palette $mood $intensity does not shift", before != after)
                    }
                }
            }
        }
    }

    /** D-06: a problem said in words reads on the page and on its own quiet tile, in every palette. */
    @Test
    fun `the alert text reads on every background`() {
        ThemePalette.entries.forEach { palette ->
            listOf(true, false).forEach { dark ->
                val colors = nookastColors(palette, dark)
                val tile = colors.textSecondary.copy(alpha = if (dark) 0.12f else 0.09f).compositeOver(colors.background)
                listOf(colors.background, colors.surface.compositeOver(colors.background), tile).forEach { ground ->
                    val c = contrast(NookFixedColors.alertText(dark), ground)
                    assertTrue("$palette dark=$dark text $c", c >= 4.5)
                    val dot = contrast(NookFixedColors.alertCoral(dark), ground)
                    println("$palette dark=$dark text ${"%.2f".format(c)} dot ${"%.2f".format(dot)}")
                }
            }
        }
    }
}
