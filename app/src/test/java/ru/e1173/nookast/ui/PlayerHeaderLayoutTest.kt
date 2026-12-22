package ru.e1173.nookast.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.ThemePalette
import ru.e1173.nookast.designsystem.nookastColors

/**
 * BL-036: on a narrow phone the Description tab ran under the heart-and-queue capsule (320 dp in both
 * languages; at 346 dp it touched it). Both tab labels must stay whole and clear of the capsule.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class PlayerHeaderLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    private fun check(qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        val res = RuntimeEnvironment.getApplication().resources
        compose.setContent {
            CompositionLocalProvider(LocalNookastColors provides nookastColors(ThemePalette.WINTER, dark = true)) {
                PlayerHeader(
                    wide = false,
                    largeControls = false,
                    selectedTab = NowPlayingTab.PLAYBACK,
                    onTabSelected = {},
                    onCollapse = {},
                    onOpenUpNext = {},
                    isSaved = false,
                    onToggleSaved = {},
                )
            }
        }
        // The qualifiers must have reached the window, or the narrow widths below prove nothing.
        assertEquals("root width", res.displayMetrics.widthPixels, compose.onRoot().fetchSemanticsNode().size.width)
        val capsule = compose.onNodeWithContentDescription(res.getString(R.string.add_episode_to_favorites))
            .fetchSemanticsNode().boundsInRoot
        val arrow = compose.onNodeWithContentDescription(res.getString(R.string.collapse_player))
            .fetchSemanticsNode().boundsInRoot
        for (tab in listOf(R.string.playback_tab, R.string.description_tab)) {
            val label = res.getString(tab)
            val node = compose.onNodeWithText(label).fetchSemanticsNode()
            val bounds: Rect = node.boundsInRoot
            // At least 4 dp of air before the capsule: at 346 dp the label used to touch it.
            val gap = 4f * res.displayMetrics.density
            assertTrue("$qualifiers: «$label» ends at ${bounds.right}, the capsule starts at ${capsule.left}", bounds.right + gap <= capsule.left)
            assertTrue("$qualifiers: «$label» starts at ${bounds.left}, the arrow ends at ${arrow.right}", bounds.left >= arrow.right)
            val layouts = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            assertFalse("$qualifiers: «$label» is cut", layouts.single().hasVisualOverflow)
        }
        assertTrue(compose.onNodeWithText(res.getString(R.string.description_tab)).fetchSemanticsNode().config.contains(SemanticsProperties.Text))
    }

    @Test
    fun englishAt320dp() = check("en-w320dp-h640dp-xhdpi")

    @Test
    fun russianAt320dp() = check("ru-w320dp-h640dp-xhdpi")

    @Test
    fun englishAt346dp() = check("en-w346dp-h780dp-xxhdpi")

    @Test
    fun russianAt346dp() = check("ru-w346dp-h780dp-xxhdpi")
}
