package ru.e1173.nookast.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.data.remote.DashboardAnalytics
import ru.e1173.nookast.data.remote.DashboardDay
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.ui.theme.NookastTheme

/** «Your week» on Home (BL-072). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
class DashboardWeekCardTest {
    @get:Rule
    val compose = createComposeRule()

    private var analytics by mutableStateOf(week(0, 0, 1500, 0, 3600, 0, 600))
    private var opened = 0
    private var podcastKnown = true

    // 2026-12-23 is a Wednesday, so the last day, today, is a Tuesday.
    private fun week(vararg seconds: Int) = DashboardAnalytics(
        weeklyCompletedEpisodes = 3,
        recentDays = seconds.mapIndexed { index, value -> DashboardDay("2026-12-${23 + index}", value.toLong()) },
        weekPodcastName = "Journal Show",
        weekPodcastSeconds = 4200,
    )

    private fun show() = compose.setContent {
        NookastTheme {
            CompositionLocalProvider(LocalNookastColors provides LocalNookastColors.current) {
                DashboardWeekCard(analytics, loading = false, large = false, onOpenPodcast = if (podcastKnown) ({ opened++ }) else null)
            }
        }
    }

    private fun day(spoken: String) = compose.onNodeWithContentDescription(spoken)

    @Test
    fun `the total, the average, one line of totals and the podcast`() {
        show()
        // 5700 s over the week, a seventh of it a day.
        compose.onNodeWithText("1 h 35 min").assertIsDisplayed()
        compose.onNodeWithText("13 min a day on average").assertIsDisplayed()
        compose.onNodeWithText("3 finished · 3 days with listening").assertIsDisplayed()
        compose.onNodeWithText("Journal Show").performClick()
        assertEquals(1, opened)
        compose.onAllNodesWithText("Observations").assertCountEquals(0)
    }

    @Test
    fun `the figure stands over today, then over the chosen day`() {
        show()
        day("Tuesday · 10 min").assertIsSelected()
        compose.onNodeWithText("10 min").assertIsDisplayed()

        day("Sunday · 1 h 0 min").performClick()
        day("Sunday · 1 h 0 min").assertIsSelected()
        day("Tuesday · 10 min").assertIsNotSelected()
        compose.onNodeWithText("1 h 0 min").assertIsDisplayed()
        compose.onAllNodesWithText("10 min").assertCountEquals(0)

        // A second tap goes back to today.
        day("Sunday · 1 h 0 min").performClick()
        day("Tuesday · 10 min").assertIsSelected()
    }

    @Test
    fun `a slide still chooses after the day has changed`() {
        show()
        // A touch before the day changes: the gesture's handler is made by the first one.
        day("Tuesday · 10 min").performTouchInput { swipeLeft(startX = centerX, endX = centerX - width * 2, durationMillis = 300) }
        compose.runOnIdle {
            analytics = analytics.copy(
                recentDays = listOf(600, 0, 0, 0, 0, 0, 60).mapIndexed { index, value ->
                    DashboardDay("2026-12-${24 + index}", value.toLong())
                },
            )
        }
        // From today, Wednesday, back to the first day, Thursday.
        day("Wednesday · 1 min").performTouchInput { swipeLeft(startX = centerX, endX = centerX - width * 6, durationMillis = 300) }
        day("Thursday · 10 min").assertIsSelected()
    }

    @Test
    fun `a podcast that left the library is named but not a button`() {
        podcastKnown = false
        show()
        compose.onNodeWithText("Journal Show").assertIsDisplayed().assertHasNoClickAction()
    }

    @Test
    fun `an empty week is calm`() {
        analytics = DashboardAnalytics(recentDays = week(0, 0, 0, 0, 0, 0, 0).recentDays)
        show()
        compose.onNodeWithText("0 finished · 0 days with listening").assertIsDisplayed()
        compose.onNodeWithText("0 min a day on average").assertIsDisplayed()
        day("Wednesday · 0 min").assertIsNotSelected()
        day("Tuesday · 0 min").assertIsSelected()
        compose.onAllNodesWithText("Podcast of the week").assertCountEquals(0)
    }

    @Test
    fun `without the days only what the server totalled is shown`() {
        analytics = DashboardAnalytics(weeklyListenSeconds = 7200, weeklyCompletedEpisodes = 1)
        show()
        compose.onNodeWithText("2 h 0 min").assertIsDisplayed()
        compose.onNodeWithText("1 finished").assertIsDisplayed()
    }

    @Test
    fun `seconds of listening are not called zero`() {
        analytics = week(0, 0, 0, 0, 0, 0, 30)
        show()
        day("Tuesday · 1 min").assertIsSelected()
    }
}
