package ru.e1173.nookast.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** DEC-082: with the source card open Play stays as bright as before, the rest is dimmed, taps go to the dim. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w320dp-h320dp-mdpi")
class PlaySpotlightTest {
    @get:Rule
    val compose = createComposeRule()

    private var open by mutableStateOf(false)
    private var plays = 0
    private var dismissals = 0

    private fun show(dark: Boolean, ownLayer: Boolean = false) = compose.setContent {
        val colors = nookastColors(ThemePalette.WINTER, dark = dark)
        val spotlight = rememberPlaySpotlight()
        CompositionLocalProvider(LocalNookastColors provides colors, LocalPlaySpotlight provides spotlight) {
            Box(Modifier.size(300.dp).background(Color.Gray).testTag("screen"), contentAlignment = Alignment.Center) {
                Box(if (ownLayer) Modifier.size(200.dp).graphicsLayer(clip = true) else Modifier, contentAlignment = Alignment.Center) {
                    NookPlayPauseButton(playing = true, buffering = false, enabled = true, contentDescription = "play", onClick = { plays++ })
                }
                NookFocusScrim(visible = open, onDismiss = { dismissals++ }, spotlight = spotlight)
            }
        }
    }

    private fun pixels(): PixelMap {
        compose.waitForIdle()
        return compose.onNodeWithTag("screen").captureToImage().toPixelMap()
    }

    private fun brightness(c: Color) = (c.red + c.green + c.blue) / 3f

    private fun tint(c: Color) = c.blue - c.red

    private fun check(dark: Boolean) {
        show(dark)
        val before = pixels()
        open = true
        val after = pixels()
        // Inside the disc, clear of the glyph.
        val disc = 150 to 120
        assertEquals("Play keeps its colour", before[disc.first, disc.second], after[disc.first, disc.second])
        // 12 dp off the disc: the light at night, by its colour against the corner (the day ink is bluish itself). As strong as
        // before: drawn twice it would be stronger, left under the dim weaker.
        val halo = 150 to 150 + 40 + 12
        val own = tint(before[halo.first, halo.second]) - tint(before[5, 5])
        if (dark) assertTrue("the glow shows at all: $own", own > .05f)
        assertEquals("the light around Play", own, tint(after[halo.first, halo.second]) - tint(after[5, 5]), .02f)
        assertTrue("the corner is dimmed", brightness(after[5, 5]) < brightness(before[5, 5]) - .05f)
        compose.onNodeWithTag("screen").performTouchInput { click(Offset(150f, 150f)) }
        compose.waitForIdle()
        assertEquals("a tap on Play closes the card", 1, dismissals)
        assertEquals("and does not pause", 0, plays)
        open = false
        val closed = pixels()
        assertEquals("the dim leaves nothing behind", before[5, 5], closed[5, 5])
        assertEquals(before[disc.first, disc.second], closed[disc.first, disc.second])
    }

    @Test
    fun darkPlayStaysBright() = check(dark = true)

    @Test
    fun lightPlayStaysBright() = check(dark = false)

    /**
     * Review of afa48c9: Play sits in a layer of its own (the scrolled panel), so the switch between «in
     * its place» and «above the dim» must reach both layers in one frame. Every frame of opening, closing
     * and opening again shows Play once. The test draws each frame with the changes already delivered, so it
     * does not see a change that comes a frame late; it guards the rest.
     */
    @Test
    fun playIsDrawnOnceInEveryFrame() {
        show(dark = true, ownLayer = true)
        val before = pixels()
        val disc = 150 to 120
        val halo = 150 to 150 + 40 + 12
        val own = tint(before[halo.first, halo.second]) - tint(before[5, 5])
        compose.mainClock.autoAdvance = false
        for (target in listOf(true, false, true, false)) {
            compose.runOnUiThread { open = target }
            repeat(40) { frame ->
                compose.mainClock.advanceTimeByFrame()
                val now = compose.onNodeWithTag("screen").captureToImage().toPixelMap()
                assertEquals("open=$target, frame $frame: Play", before[disc.first, disc.second], now[disc.first, disc.second])
                assertEquals("open=$target, frame $frame: its light", own, tint(now[halo.first, halo.second]) - tint(now[5, 5]), .03f)
            }
        }
    }
}
