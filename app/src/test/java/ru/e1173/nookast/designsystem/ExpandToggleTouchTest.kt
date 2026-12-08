package ru.e1173.nookast.designsystem

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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

/**
 * Design audit X-4: «More» under a text block answers touches over 48 dp while the layout keeps
 * its drawn height, also inside an expanding block as on the podcast page.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-440dpi", application = android.app.Application::class)
class ExpandToggleTouchTest {
    @get:Rule
    val compose = createComposeRule()

    private var toggles = 0
    private var neighbourTaps = 0
    private var rowHeightPx = 0

    private fun show(insideAnimatedBlock: Boolean) {
        compose.setContent {
            CompositionLocalProvider(LocalNookastColors provides nookastColors(ThemePalette.SIGNATURE, dark = false)) {
                Column {
                    // A clickable neighbour right above, as the text block on the podcast page: Compose's own
                    // widening of small targets gives way to a direct hit, the overhang must not.
                    Box(Modifier.fillMaxWidth().height(40.dp).clickable { neighbourTaps++ })
                    val toggle: @Composable () -> Unit = {
                        NookExpandToggle(
                            expanded = false,
                            moreLabel = "More",
                            lessLabel = "Show less",
                            onToggle = { toggles++ },
                            modifier = Modifier.testTag("toggle").onSizeChanged { rowHeightPx = it.height },
                        )
                    }
                    if (insideAnimatedBlock) {
                        AnimatedVisibility(visible = true, enter = expandVertically()) { Column { toggle() } }
                    } else {
                        toggle()
                    }
                    Spacer(Modifier.height(40.dp))
                }
            }
        }
        compose.waitForIdle()
    }

    /** Taps [dy] dp above (negative) or below the centre of the label. */
    private fun tapFromLabelCentre(dy: Float) {
        val label = compose.onNodeWithText("More", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val node = compose.onNodeWithTag("toggle", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val shift = dy * compose.density.density
        compose.onNodeWithTag("toggle", useUnmergedTree = true).performTouchInput {
            val at = Offset(label.center.x - node.left, label.center.y - node.top + shift)
            down(at)
            up()
        }
        compose.waitForIdle()
    }

    private fun assertTouchTarget() {
        val heightDp = rowHeightPx / compose.density.density
        assertTrue("drawn height $heightDp dp", heightDp in 24f..44f)
        toggles = 0
        // 22 dp from the label centre: inside a 48 dp target, outside the drawn height.
        tapFromLabelCentre(-22f)
        tapFromLabelCentre(22f)
        assertEquals(2, toggles)
        assertEquals("the neighbour above must not take the toggle's touch", 0, neighbourTaps)
        // Beyond the target the neighbour gets the touch.
        tapFromLabelCentre(-34f)
        assertEquals(2, toggles)
        assertEquals(1, neighbourTaps)
    }

    @Test
    fun plainBlock() {
        show(insideAnimatedBlock = false)
        assertTouchTarget()
    }

    @Test
    fun insideExpandingBlock() {
        show(insideAnimatedBlock = true)
        assertTouchTarget()
    }
}
