package ru.e1173.nookast.designsystem

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** BL-041: with TalkBack or a knob the focus goes to the boost's slider and back to its button. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DockBoostFocusTest {
    @get:Rule
    val compose = createComposeRule()

    private var expanded by mutableStateOf(false)
    private var db by mutableIntStateOf(6)

    /** Robolectric starts as if a keyboard was used last. */
    private val touch = object : InputModeManager {
        override val inputMode = InputMode.Touch
        override fun requestInputMode(inputMode: InputMode) = false
    }

    private fun show(screenReader: Boolean) {
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(AccessibilityManager::class.java))
            .setTouchExplorationEnabled(screenReader)
        compose.setContent {
            CompositionLocalProvider(LocalNookastColors provides nookastColors(ThemePalette.WINTER, dark = true), LocalInputModeManager provides touch) {
                NookActionDock(
                    downloadState = DockDownloadState.entries.first(),
                    downloadProgress = null,
                    downloadLabel = "Download",
                    downloadEnabled = true,
                    playedLabel = "Played",
                    played = false,
                    onDownload = {},
                    onPlayed = {},
                    modifier = Modifier.width(380.dp),
                    boost = DockBoost(
                        valueDb = db,
                        maxDb = 30,
                        valueText = "+$db dB",
                        label = "Boost",
                        expanded = expanded,
                        onExpandedChange = { expanded = it },
                        onChange = { db = it },
                        openLabel = "Open",
                        closeLabel = "Close",
                        settingsLabel = "Settings",
                        onSettings = {},
                    ),
                )
            }
        }
    }

    private val slider = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
    private fun focused(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher and isFocused()).fetchSemanticsNodes().firstOrNull()

    @Test
    fun `the focus follows the panel and the arrows move it by a decibel`() {
        show(screenReader = true)
        expanded = true
        compose.waitForIdle()
        assertNotNull("the slider has the focus", focused(slider))
        compose.onNode(slider).performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNode(slider).performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNode(slider).performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        assertEquals(7, db)
        expanded = false
        compose.waitForIdle()
        val button = focused(hasContentDescription("Boost"))
        assertNotNull("the button has it back", button)
        assertEquals(null, button!!.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo))
    }

    @Test
    fun `a finger keeps its focus where it is`() {
        show(screenReader = false)
        expanded = true
        compose.waitForIdle()
        assertFalse(focused(slider) != null)
    }
}
