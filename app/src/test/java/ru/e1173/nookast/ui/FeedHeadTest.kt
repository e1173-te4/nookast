package ru.e1173.nookast.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.NookTextSegments
import ru.e1173.nookast.designsystem.wholeLinks
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertFalse
import ru.e1173.nookast.ui.theme.NookastTheme

/** «Inbox | All» stands at the right of the Feed's name on the narrowest usual phone (DEC-098, frame n-fe). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class FeedHeadTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()

    /** What a 360 dp screen leaves between its margins. */
    private fun show(width: Dp = 334.dp) = compose.setContent {
        NookastTheme {
            Box(Modifier.wrapContentSize(Alignment.TopStart).width(width)) {
                FeedHead(
                    title = stringResource(R.string.feed_title),
                    count = { ListCount(app.resources.getQuantityString(R.plurals.dashboard_episode_count, 100, 100), false, 1f) },
                    glyph = { Box(Modifier.size(44.dp)) },
                    switch = { NookTextSegments(stringResource(R.string.feed_inbox) to stringResource(R.string.feed_all), 0, {}) },
                    play = { Text("play") },
                    controls = {
                        Spacer(Modifier.weight(1f))
                        Box(Modifier.size(130.dp, 44.dp))
                    },
                    scale = 1f,
                )
            }
        }
    }

    /** The name keeps every letter. */
    private fun assertWhole() {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(app.getString(R.string.feed_title)).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertFalse("the name is cut", layouts.single().isLineEllipsized(0))
    }

    /** On two lines it would make the head jump with every tap on the switch. */
    private fun assertCountOnOneLine() {
        val layouts = mutableListOf<TextLayoutResult>()
        val count = app.resources.getQuantityString(R.plurals.dashboard_episode_count, 100, 100)
        compose.onNodeWithText(count).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals("lines of the count", 1, layouts.single().lineCount)
    }

    private fun assertBeside(beside: Boolean, width: Dp = 334.dp) {
        val title = compose.onNodeWithText(app.getString(R.string.feed_title)).assertIsDisplayed().getUnclippedBoundsInRoot()
        val all = compose.onNodeWithText(app.getString(R.string.feed_all)).assertIsDisplayed().getUnclippedBoundsInRoot()
        val play = compose.onNodeWithText("play").getUnclippedBoundsInRoot()
        assertTrue("switch ${if (beside) "beside" else "under"} the name: $title $all", (all.top < title.bottom) == beside)
        assertTrue("the end of the row: $all", !beside || all.right > width - 24.dp && all.right <= width)
        assertTrue("room between the name and the switch: $title $all", !beside || all.left - title.right > 12.dp)
        assertTrue("Play is under both: $play", play.top >= title.bottom && play.top >= all.bottom)
        assertWhole()
        assertCountOnOneLine()
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-w360dp-h800dp-320dpi", application = android.app.Application::class)
    fun `beside the name in Russian`() {
        show()
        assertBeside(true)
    }

    /** The emulator of the frames: 1080 px at 500 dpi are 346 dp, and the head did not fit by 1 dp. */
    @Test
    @Config(sdk = [35], qualifiers = "ru-w345dp-h782dp-480dpi", application = android.app.Application::class)
    fun `beside the name in Russian on a narrow phone`() {
        show(319.dp)
        assertBeside(true, 319.dp)
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-w360dp-h800dp-320dpi", application = android.app.Application::class)
    fun `beside the name in English`() {
        show()
        assertBeside(true)
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-w737dp-h805dp-480dpi", application = android.app.Application::class)
    fun `one row on a Fold`() {
        show(705.dp)
        val title = compose.onNodeWithText(app.getString(R.string.feed_title)).getUnclippedBoundsInRoot()
        val play = compose.onNodeWithText("play").getUnclippedBoundsInRoot()
        val all = compose.onNodeWithText(app.getString(R.string.feed_all)).getUnclippedBoundsInRoot()
        assertTrue("$title $all $play", play.top < title.bottom && all.right < play.left && title.right < all.left)
        assertWhole()
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-w360dp-h800dp-320dpi", fontScale = 1.15f, application = android.app.Application::class)
    fun `slightly larger type keeps it beside the name`() {
        show()
        assertBeside(true)
        val sizes = listOf(R.string.feed_inbox, R.string.feed_all).map { word ->
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(app.getString(word)).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse("the word is cut", layouts.single().isLineEllipsized(0))
            layouts.single().layoutInput.style.fontSize
        }
        assertEquals("both words have one size", sizes[0], sizes[1])
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-w320dp-h700dp-320dpi", fontScale = 1.2f, application = android.app.Application::class)
    fun `without room beside the name it keeps its full width below`() {
        show(294.dp)
        assertBeside(false, 294.dp)
        val inbox = compose.onNodeWithText(app.getString(R.string.feed_inbox)).getUnclippedBoundsInRoot()
        val all = compose.onNodeWithText(app.getString(R.string.feed_all)).getUnclippedBoundsInRoot()
        assertTrue("the switch is squeezed: $inbox $all", all.right - inbox.left > 140.dp)
    }

    @Test
    fun `the still wave ends between two links`() {
        assertEquals(0f, wholeLinks(0f, 16f), 0f)
        assertEquals(16f, wholeLinks(1f, 16f), 0f)
        assertEquals(48f, wholeLinks(45f, 16f), 0f)
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-w360dp-h800dp-320dpi", fontScale = 1.5f, application = android.app.Application::class)
    fun `very large type moves it under the name`() {
        show()
        assertBeside(false)
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-w360dp-h800dp-320dpi", fontScale = 1.5f, application = android.app.Application::class)
    fun `very large type leaves the count whole in English`() {
        show()
        assertBeside(false)
    }
}
