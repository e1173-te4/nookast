package ru.e1173.nookast.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** BL-082: on the Description tab the cover is off the screen and its visible bounds are empty. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w320dp-h320dp-mdpi")
class NewYearGarlandTest {
    @get:Rule
    val compose = createComposeRule()

    private var cover by mutableStateOf(COVER)

    private fun show() = compose.setContent {
        CompositionLocalProvider(LocalNookastColors provides nookastColors(ThemePalette.WINTER, dark = true)) {
            Box(Modifier.size(300.dp).background(Color.Black).testTag("screen")) {
                NewYearGarland(cover, Modifier.matchParentSize())
            }
        }
    }

    private fun drawsSomething(): Boolean {
        val pixels = compose.onNodeWithTag("screen").captureToImage().toPixelMap()
        return (0 until pixels.height).any { y -> (0 until pixels.width).any { x -> pixels[x, y] != Color.Black } }
    }

    @Test
    fun `a cover that left the screen has no garland and a returned one has`() {
        // The twinkle never ends, so the clock is stepped by hand.
        compose.mainClock.autoAdvance = false
        show()
        compose.mainClock.advanceTimeByFrame()
        assertTrue("visible cover", drawsSomething())
        for (gone in listOf(Rect.Zero, Rect(0f, 50f, 0f, 250f), Rect(50f, 0f, 250f, 0f), Rect(-40f, 50f, -60f, 250f))) {
            cover = gone
            compose.mainClock.advanceTimeByFrame()
            assertFalse("$gone", drawsSomething())
        }
        cover = COVER
        compose.mainClock.advanceTimeByFrame()
        assertTrue("returned cover", drawsSomething())
    }

    private companion object {
        val COVER = Rect(50f, 50f, 250f, 250f)
    }
}
