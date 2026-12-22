package ru.e1173.nookast.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.core.sync.HiddenLabelChoice
import ru.e1173.nookast.ui.theme.NookastTheme

/** The label text in the settings keeps to the server's rules and asks before it leaves episodes behind (DEC-092). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
class HiddenLabelSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    private val chosen = mutableListOf<Pair<String, Boolean>>()

    private fun show(marked: Int) = compose.setContent {
        NookastTheme { HiddenLabelEditor(HiddenLabelChoice("Old", marked), 48.dp) { name, rename -> chosen += name to rename } }
    }

    private fun type(text: String) = compose.onNode(hasSetTextAction()).performTextReplacement(text)

    @Test
    fun `an empty or unchanged text cannot be saved and a long one is cut`() {
        show(marked = 0)
        compose.onNodeWithText("Save").assertIsNotEnabled()
        type("   ")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Enter at least one character").assertExists()
        type("x".repeat(70))
        compose.onNodeWithText("64 of 64").assertExists()
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals(listOf("x".repeat(64) to true), chosen)
    }

    @Test
    fun `with marked episodes the rename is asked about and both answers count`() {
        show(marked = 3)
        type(" New ")
        compose.onNodeWithText("Save").performClick()
        assertEquals("nothing changes before the answer", emptyList<Any>(), chosen)
        compose.onNodeWithText("Don't rename").performClick()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Rename").performClick()
        assertEquals(listOf("New" to false, "New" to true), chosen)
    }

    @Test
    fun `another case is the same label and needs no question`() {
        show(marked = 3)
        type("OLD")
        compose.onNodeWithText("Save").performClick()
        assertEquals(listOf("OLD" to true), chosen)
    }
}
