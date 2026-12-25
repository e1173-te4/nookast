package ru.e1173.nookast.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.data.stats.HomeStats
import ru.e1173.nookast.data.stats.ReleaseYear
import ru.e1173.nookast.ui.theme.NookastTheme

/** «Time receiver» on Home (BL-119). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w346dp-h1200dp-420dpi", application = android.app.Application::class)
class HomeReceiverTest {
    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.of(2026, 12, 24)

    private fun year(year: Int, episodes: Int, day: Int, vararg podcasts: String) =
        ReleaseYear(year, episodes, podcasts.toList(), LocalDateTime.of(2026, 12, day, 12, 0))

    private fun show(vararg years: ReleaseYear) = compose.setContent {
        NookastTheme { HomeReceiver(HomeStats(years = years.toList()), today, large = false) }
    }

    private fun spoken() = compose.onNodeWithContentDescription("Release year").fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    @Test
    fun `opens on the year of the last old episode and tunes to another`() {
        show(year(2022, 3, 1, "Old One"), year(2024, 2, 20, "Middle", "Other"), year(2026, 5, 23, "New"))
        assertEquals("2024, 2 episodes, Middle, Other", spoken())
        compose.onNodeWithText("Half of your episodes came out before 2026").assertIsDisplayed()

        compose.onNodeWithContentDescription("Release year").performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        assertEquals("2022, 3 episodes, Old One", spoken())
        // A year without episodes is still there to stop at.
        compose.onNodeWithContentDescription("Release year").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        assertEquals("2023, 0 episodes", spoken())
    }

    @Test
    fun `a finger along the bars chooses the year under it`() {
        show(year(2022, 3, 1, "Old One"), year(2024, 2, 20, "Middle"), year(2026, 5, 23, "New"))
        compose.onNodeWithContentDescription("Release year").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width * 0.05f, height * 0.2f))
            repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(width * 0.09f, 0f)) }
            up()
        }
        assertTrue(spoken(), spoken().startsWith("2026, 5 episodes"))
    }

    @Test
    fun `hidden under three years`() {
        show(year(2025, 3, 1, "Old One"), year(2026, 5, 23, "New"))
        compose.onAllNodesWithText("Time receiver").assertCountEquals(0)
    }

    @Test
    fun `the kept year outlives other columns`() {
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        val years = (2014..2026).map { year(it, 2, 1, "Show $it") }
        var shown = years
        restoration.setContent { NookastTheme { HomeReceiver(HomeStats(years = shown), today, large = false) } }
        compose.onNodeWithContentDescription("Release year").performSemanticsAction(SemanticsActions.SetProgress) { it(12f) }
        assertEquals("2026, 2 episodes, Show 2026", spoken())
        // 2014 has left the twelve months: there are fewer columns than the old index.
        shown = years.drop(1)
        restoration.emulateSavedInstanceStateRestore()
        assertEquals("2026, 2 episodes, Show 2026", spoken())
    }

    @Test
    fun `the sky has a button only when it can be opened`() {
        val years = listOf(year(2020, 3, 1, "A"), year(2025, 3, 1, "B"), year(2026, 5, 23, "C"))
        var opened = 0
        val open = androidx.compose.runtime.mutableStateOf<(() -> Unit)?>(null)
        compose.setContent { NookastTheme { HomeReceiver(HomeStats(years = years), today, large = false, onOpenSky = open.value) } }
        compose.onAllNodesWithText("My sky").assertCountEquals(0)
        open.value = { opened++ }
        compose.onNodeWithText("My sky").performClick()
        assertEquals(1, opened)
    }
}
