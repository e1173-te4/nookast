package ru.e1173.nookast.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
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

/** The five section rows of the phone settings show their title and summary whole (BL-024, 1.2.8 §4). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class SettingsSectionListLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    private fun check(language: String, width: Int, fontScale: Float) {
        RuntimeEnvironment.setQualifiers("$language-w${width}dp-h780dp-xhdpi")
        RuntimeEnvironment.setFontScale(fontScale)
        val res = RuntimeEnvironment.getApplication().resources
        compose.setContent {
            // The screen's own side padding (SettingsScreen).
            Box(Modifier.padding(horizontal = 12.dp)) {
                PhoneSettingsSectionList(touchTarget = 48.dp, onBack = {}, onSectionSelected = {}, showBack = false, showTitle = false)
            }
        }
        assertEquals("root width", res.displayMetrics.widthPixels, compose.onRoot().fetchSemanticsNode().size.width)
        SettingsSection.entries.forEach { section ->
            listOf(section.titleResource, section.descriptionResource).forEach { id ->
                val text = res.getString(id)
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
                    .config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                val layout = layouts.single()
                // didOverflowWidth is no use here: the layout from semantics keeps the parent width, so it is always true.
                assertFalse("$language $width dp ×$fontScale: «$text» is cut", layout.didOverflowHeight || layout.isLineEllipsized(layout.lineCount - 1))
                assertEquals("$language $width dp ×$fontScale: «$text» is whole", text.length, layout.getLineEnd(layout.lineCount - 1))
                // A summary is a hint: past two lines the string is too long.
                assertTrue("$language $width dp ×$fontScale: «$text» takes ${layout.lineCount} lines", layout.lineCount <= 2)
            }
        }
    }

    @Test fun english320() = check("en", 320, 1f)

    @Test fun english320large() = check("en", 320, 1.3f)

    @Test fun english360() = check("en", 360, 1f)

    @Test fun english360large() = check("en", 360, 1.3f)

    @Test fun russian320() = check("ru", 320, 1f)

    @Test fun russian320large() = check("ru", 320, 1.3f)

    @Test fun russian360() = check("ru", 360, 1f)

    @Test fun russian360large() = check("ru", 360, 1.3f)
}
