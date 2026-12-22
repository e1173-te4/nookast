package ru.e1173.nookast.designsystem

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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

/** The slider of the settings and of the boost over Material 3 1.5, where only `SliderState` is left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NookSliderTest {
    @get:Rule
    val compose = createComposeRule()

    private var value by mutableFloatStateOf(0f)
    private var finished = 0

    private fun show(accept: Boolean = true) = compose.setContent {
        CompositionLocalProvider(LocalNookastColors provides nookastColors(ThemePalette.WINTER, dark = true)) {
            NookSlider(
                value = value,
                onValueChange = { if (accept) value = it },
                valueRange = 0f..30f,
                modifier = Modifier.width(300.dp).testTag("slider"),
                onValueChangeFinished = { finished++ },
            )
        }
    }

    @Test
    fun `a tap sets the value under the finger`() {
        show()
        compose.onNodeWithTag("slider").performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(15f, value, 1f)
            assertEquals(1, finished)
        }
    }

    @Test
    fun `a drag follows the finger to the end and reports it once`() {
        show()
        compose.onNodeWithTag("slider").performTouchInput {
            down(centerLeft)
            repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(width / 20f, 0f)) }
        }
        compose.runOnIdle { assertTrue("halfway: $value", value in 11f..16f) }
        compose.onNodeWithTag("slider").performTouchInput {
            repeat(12) { moveBy(androidx.compose.ui.geometry.Offset(width / 20f, 0f)) }
            up()
        }
        compose.runOnIdle {
            assertEquals(30f, value, 0f)
            assertEquals(1, finished)
        }
    }

    @Test
    fun `a value set from outside is where the next drag starts`() {
        show()
        compose.runOnIdle { value = 30f }
        compose.onNodeWithTag("slider").performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(15f, value, 1f) }
    }
}
