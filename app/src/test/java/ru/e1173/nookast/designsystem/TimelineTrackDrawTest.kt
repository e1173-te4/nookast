package ru.e1173.nookast.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the themes really draw by day (BL-048): the unplayed part in `timelineTrack`; in Winter the frosted end stronger than it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
class TimelineTrackDrawTest {
    @get:Rule
    val compose = createComposeRule()

    private var palette by mutableStateOf(ThemePalette.SIGNATURE)

    private fun PixelMap.column(fraction: Float): List<Color> = (0 until height).map { this[(width * fraction).toInt(), it] }

    private fun distance(a: Color, b: Color) = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    @Test
    fun `by day every theme draws the unplayed part in its own track colour`() {
        compose.setContent {
            val colors = nookastColors(palette, dark = false)
            Box(Modifier.size(300.dp, 24.dp).testTag("line").background(colors.background)) {
                Spacer(Modifier.fillMaxSize().themedTimeline(palette, colors, listOf(0f to 1f), FRACTION, rememberThemeMotion(false), 1f))
            }
        }
        ThemePalette.entries.forEach { theme ->
            compose.runOnUiThread { palette = theme }
            compose.waitForIdle()
            val colors = nookastColors(theme, dark = false)
            val pixels = compose.onNodeWithTag("line").captureToImage().toPixelMap()
            val expected = colors.timelineTrack.compositeOver(colors.background)
            val nearest = pixels.column(0.85f).minOf { distance(it, expected) }
            assertTrue("$theme unplayed part differs from timelineTrack by $nearest", nearest < 0.02f)
            if (theme == ThemePalette.WINTER) {
                // The frosted end beside the thumb used to fade into the background.
                // The darkest pixel of the column: white sparkles lie over the ice.
                val passed = pixels.column(FRACTION - 0.01f).minOf { it.luminance() }
                assertTrue("Winter: passed $passed, track ${expected.luminance()}", passed < expected.luminance())
            }
        }
    }

    private companion object {
        const val FRACTION = 0.4f
    }
}
