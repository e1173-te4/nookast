package ru.e1173.nookast.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.ui.theme.NookastTheme

/** The line lies over a list: a finger that misses «Undo» must not open the row underneath. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
class NookSnackbarTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `a tap beside the action stays on the line`() {
        val done = mutableListOf<String>()
        compose.setContent {
            NookastTheme {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().clickable { done += "row" })
                    NookSnackbar("Removed", "Undo", onAction = { done += "undo" }, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
        compose.onNodeWithText("Removed", useUnmergedTree = true).performTouchInput {
            down(center)
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), done)
        compose.onNodeWithText("Undo", useUnmergedTree = true).performTouchInput {
            down(center)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("undo"), done)
        compose.onRoot().performTouchInput {
            down(topCenter.copy(y = 40f))
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("undo", "row"), done)
    }
}
