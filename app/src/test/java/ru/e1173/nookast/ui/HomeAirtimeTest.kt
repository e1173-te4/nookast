package ru.e1173.nookast.ui

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.data.remote.DashboardAnalytics
import ru.e1173.nookast.data.remote.DashboardDay
import ru.e1173.nookast.data.stats.HomeStats
import ru.e1173.nookast.ui.theme.NookastTheme

/** «Total airtime» on Home and its comparisons (BL-119). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w346dp-h1200dp-420dpi", application = android.app.Application::class)
class HomeAirtimeTest {
    @get:Rule
    val compose = createComposeRule()

    private val week = DashboardAnalytics(recentDays = listOf(DashboardDay("2026-12-23", 7200), DashboardDay("2026-12-24", 2880)))
    private val real = HomeStats(listenedMinutes = 95_943, ownSeconds = 305 * 3600L + 60, imported = true, userSince = LocalDate.of(2025, 10, 20))

    private fun show(stats: HomeStats, week: DashboardAnalytics? = this.week) = compose.setContent {
        NookastTheme { HomeAirtime(stats, week, comparisonSeed = 1, large = false) }
    }

    @Test
    fun `the total, its two parts and the week`() {
        show(real)
        compose.onNodeWithText("1599 hours").assertIsDisplayed()
        compose.onNodeWithText("That is 66 days and 15 hours nonstop").assertIsDisplayed()
        compose.onNodeWithText("1294 h").assertIsDisplayed()
        compose.onNodeWithText("305 h").assertIsDisplayed()
        compose.onNodeWithText("in PinePods since October 2025").assertIsDisplayed()
        compose.onNodeWithText("2 h 48 min in the last 7 days").assertIsDisplayed()
        compose.onNodeWithText("In that time").assertIsDisplayed()
    }

    @Test
    fun `without an import the total stands alone`() {
        show(real.copy(imported = false), week = null)
        compose.onNodeWithText("1599 hours").assertIsDisplayed()
        compose.onAllNodesWithText("brought from the past").assertCountEquals(0)
        compose.onAllNodesWithText("in the last 7 days", substring = true).assertCountEquals(0)
    }

    @Test
    fun `no section before the first hour`() {
        show(HomeStats(listenedMinutes = 59))
        compose.onAllNodesWithText("Total airtime").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "ru-w346dp-h1200dp-420dpi")
    fun `Russian says the month and the figures in their cases`() {
        show(real)
        compose.onNodeWithText("1599 часов").assertIsDisplayed()
        compose.onNodeWithText("Это 66 суток и 15 часов без перерыва").assertIsDisplayed()
        compose.onNodeWithText("в PinePods с\u00A0октября 2025").assertIsDisplayed()
    }

    @Test
    fun `figures of the comparisons`() {
        val expected = mapOf(
            AirComparison.MOON to 21L, AirComparison.ISS to 1066L, AirComparison.GAGARIN to 888L, AirComparison.VOYAGER to 33L,
            AirComparison.LORD_OF_THE_RINGS to 140L, AirComparison.NIBELUNG to 106L, AirComparison.WAR_AND_PEACE to 22L,
            AirComparison.TENNIS to 144L, AirComparison.SINGAPORE to 85L, AirComparison.SUNLIGHT to 11_512L, AirComparison.ORBIT to 171L,
            AirComparison.BAMBOO to 60L, AirComparison.ESPRESSO to 230_250L, AirComparison.SNAIL to 1599L, AirComparison.SLOTH to 1918L,
            AirComparison.TORTOISE to 415L, AirComparison.FOOTBALL to 1066L, AirComparison.TRAIN to 10L, AirComparison.HEART to 5_756_000L,
            AirComparison.NAILS to 7L, AirComparison.CAGE to 21_085L, AirComparison.TITANIC to 494L,
        )
        assertEquals(expected, AirComparison.entries.associateWith { it.count(1599) })
    }

    @Test
    fun `a comparison comes only when there is something to compare`() {
        assertNull(airComparison(0, 5))
        for (hours in 1L..500L) for (comparison in AirComparison.entries) {
            if (comparison.fits(hours)) assertTrue("$comparison at $hours h", comparison.count(hours) >= 2)
        }
        assertEquals(AirComparison.entries.toSet(), (0 until 2000).mapNotNull { airComparison(1599, it * 7919) }.toSet())
        // Another hour does not swap the joke.
        assertEquals(airComparison(1599, 42), airComparison(1600, 42))
    }

    @Test
    @Config(qualifiers = "ru")
    fun `every phrase holds its figure`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        AirComparison.entries.forEach { comparison ->
            for (count in listOf(1, 2, 5, 21)) assertTrue(resources.getQuantityString(comparison.phrase, count, "№").contains("№"))
        }
        assertEquals("1599", 1599L.figures(Locale.forLanguageTag("ru")))
        assertEquals("5 756 000", 5_756_000L.figures(Locale.forLanguageTag("ru")).replace(Regex("[\\u00A0\\u202F]"), " "))
    }
}
