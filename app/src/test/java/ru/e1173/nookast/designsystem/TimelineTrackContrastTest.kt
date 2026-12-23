package ru.e1173.nookast.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/** The unplayed part of the player's timeline (BL-048): it reads by day and stays weaker than the passed part. */
class TimelineTrackContrastTest {
    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f
        val lb = b.luminance() + 0.05f
        return maxOf(la, lb) / minOf(la, lb)
    }

    @Test
    fun `by day the unplayed track reads and stays calm in every theme`() {
        ThemePalette.entries.forEach { palette ->
            val colors = nookastColors(palette, dark = false)
            val track = contrast(colors.timelineTrack.compositeOver(colors.background), colors.background)
            println("light $palette track ${"%.2f".format(track)}")
            // 8 % ink was 1.17 to 1.19 and melted into the background; past 1.55 it competes with the passed part.
            assertTrue("$palette track $track", track in 1.4f..1.55f)
        }
    }

    @Test
    fun `by day the passed part is stronger than the unplayed one`() {
        ThemePalette.entries.forEach { palette ->
            val colors = nookastColors(palette, dark = false)
            val background = colors.background
            val track = colors.timelineTrack.compositeOver(background)
            if (palette == ThemePalette.SIGNATURE) {
                // Its passed part is the plait of two pale strands, not trackFill: the line must not outweigh them.
                listOf(SIGNATURE_LAVENDER, SIGNATURE_PEACH).forEach { strand ->
                    assertTrue("strand against the track", contrast(strand, background) > contrast(track, background))
                }
            } else {
                // Most themes fill with a gradient from the strong accent, Autumn with trackFill.
                listOf(colors.accent, colors.accentStrong, colors.trackFill).forEach { passed ->
                    val ratio = contrast(passed, track)
                    assertTrue("$palette passed part on the track $ratio", ratio >= 2f)
                }
                if (palette == ThemePalette.WINTER) {
                    assertTrue("ice beside the thumb", contrast(WINTER_ICE_DAY, background) >= 1.25f * contrast(track, background))
                }
            }
        }
    }

    @Test
    fun `at night the unplayed part shows and stays below the passed one`() {
        ThemePalette.entries.forEach { palette ->
            val colors = nookastColors(palette, dark = true)
            val track = contrast(colors.timelineTrack, colors.background)
            println("dark $palette track ${"%.2f".format(track)}")
            assertTrue("$palette", track > contrast(colors.track, colors.background))
            assertTrue("$palette $track", track in 1.5f..4.2f)
            assertTrue("$palette", contrast(colors.trackFill, colors.background) > track)
        }
    }
}
