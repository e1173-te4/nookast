package ru.e1173.nookast.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The effects that show only on some days or hours draw at any size without throwing and stay away
 * when they are off: most of the year nobody sees them (BL-082 lived through a whole release). How
 * they look is not checked, so a new design of an effect does not break these tests.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w320dp-h320dp-mdpi")
class SeasonalEffectsTest {
    @get:Rule
    val compose = createComposeRule()

    private var newYear by mutableStateOf(true)
    private var dark by mutableStateOf(true)
    private var sky by mutableStateOf(SkyState.None)
    private var size by mutableStateOf(DpSize(200.dp, 60.dp))

    @After
    fun tearDown() {
        skyCoverTint.value = null
    }

    private fun show(content: @Composable () -> Unit) {
        // Snow never comes to rest, so the clock is stepped by hand.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalNookastColors provides nookastColors(ThemePalette.WINTER, dark = dark),
                LocalNewYear provides newYear,
                LocalSkyState provides sky,
            ) {
                Box(Modifier.size(300.dp).background(Color.Black).testTag("screen")) { content() }
            }
        }
        frame()
    }

    private fun frame() {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
    }

    private fun drawsSomething(): Boolean {
        val pixels = compose.onNodeWithTag("screen").captureToImage().toPixelMap()
        return (0 until pixels.height).any { y -> (0 until pixels.width).any { x -> pixels[x, y] != Color.Black } }
    }

    @Test
    fun `snow falls on any size of screen`() {
        show { NewYearSnowfall(Modifier.size(size)) }
        for ((width, height) in SIZES) {
            size = DpSize(width.dp, height.dp)
            frame()
            drawsSomething()
        }
        size = DpSize(300.dp, 300.dp)
        // Every flake passes the ends of its way within a few seconds.
        val seen = (0 until 8).count {
            compose.mainClock.advanceTimeBy(1_000)
            drawsSomething()
        }
        assertEquals(8, seen)
    }

    @Test
    fun `snow lies on elements of any size and only in the New Year mood`() {
        show { Box(Modifier.padding(20.dp)) { Box(Modifier.size(size).snowDusted(16.dp, seed = 3)) } }
        for ((width, height) in SIZES) {
            size = DpSize(width.dp, height.dp)
            frame()
            drawsSomething()
        }
        size = DpSize(200.dp, 60.dp)
        for (night in listOf(true, false)) {
            dark = night
            newYear = true
            frame()
            assertEquals("dark $night, mood on", true, drawsSomething())
            newYear = false
            frame()
            assertEquals("dark $night, mood off", false, drawsSomething())
        }
    }

    @Test
    fun `every sky lights a dark theme at any strength and never a light one`() {
        show { Box(Modifier.size(size).then(skyOverlay())) }
        for (mood in SkyMood.entries) {
            for (cover in listOf(null, Color.Red)) {
                skyCoverTint.value = cover
                for ((width, height) in SIZES + (300 to 300)) {
                    size = DpSize(width.dp, height.dp)
                    for (intensity in listOf(0f, 0.01f, 1f)) {
                        sky = SkyState(mood, intensity)
                        frame()
                        val lit = drawsSomething()
                        if (width == 300 && intensity == 1f) assertEquals("$mood, cover $cover", mood != SkyMood.NONE, lit)
                    }
                }
                dark = false
                frame()
                assertEquals("light theme, $mood", false, drawsSomething())
                dark = true
            }
        }
    }

    private companion object {
        /** Gone, a hairline, narrower than the corners and wider than high. */
        val SIZES = listOf(0 to 0, 0 to 100, 100 to 0, 1 to 1, 20 to 20, 300 to 4)
    }
}
