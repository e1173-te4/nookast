package ru.e1173.nookast.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.data.local.PodcastSubscriptionEntity
import ru.e1173.nookast.data.local.OwnProgress
import ru.e1173.nookast.data.remote.PodcastEpisodeProgress
import ru.e1173.nookast.data.stats.HomeStats
import ru.e1173.nookast.data.stats.PodcastHabit
import ru.e1173.nookast.ui.theme.NookastTheme

/** «Programme» on Home and what its Play starts (BL-119). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w346dp-h1200dp-420dpi", application = android.app.Application::class)
class HomeProgrammeTest {
    @get:Rule
    val compose = createComposeRule()

    private val opened = mutableListOf<Int>()
    private val played = mutableListOf<Int>()
    private var toggled = 0

    private fun habit(name: String, vararg weekdays: Int) =
        PodcastHabit(name, weekdays.toList(), episodes = 5, lastDay = LocalDate.of(2026, 12, 20), lastEpisodeId = 1)

    private val stats = HomeStats(
        weekdayDays = listOf(20, 18, 19, 17, 18, 3, 2),
        habits = listOf(
            habit("Journal Show", 5, 1, 2, 1, 1, 1, 0),
            habit("Night Radio", 4, 3, 3, 3, 3, 2, 2),
            habit("Wednesday Tales", 1, 2, 10, 2, 1, 1, 0),
        ),
    )

    private fun offer(id: Int, title: String, podcast: String) = TodayOffer(
        PodcastSubscriptionEntity(id, podcast, "", "", null, 0, "", "", null, "", 0L),
        episode(id * 10, title).toQueueEntry(0, podcast, ""),
    )

    private fun episode(id: Int, title: String = "Episode $id", completed: Boolean = false, media: String = "https://example.com/$id.mp3") =
        PodcastEpisodeProgress(id, title, "2026-12-01", 600, 0.0, completed, mediaUrl = media)

    private fun show(
        today: LocalDate,
        offer: TodayOffer?,
        current: Int? = null,
        known: Set<String> = setOf("Journal Show", "Night Radio", "Wednesday Tales"),
        stats: HomeStats = this.stats,
        fontScale: Float = 1f,
        large: Boolean = false,
    ) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            NookastTheme {
                HomeProgramme(
                    stats, today, offer, large = large, currentEpisodeId = current, isPlaying = true,
                    podcastIdOf = { name -> known.indexOf(name).takeIf { it >= 0 } },
                    onOpenPodcast = { opened += it },
                    actions = EpisodeListActions({ _, _ -> }, { list, index -> played += list[index].episodeId }, { toggled++ }, {}, {}, {}, {}),
                )
            }
        }
    }

    @Test
    fun `a free Thursday offers a podcast to try, the other days open theirs`() {
        show(LocalDate.of(2026, 12, 24), offer(7, "Pilot", "Echo"))
        compose.onNodeWithText("Today the air is open").assertIsDisplayed()
        compose.onNodeWithText("10 of 17 days with this podcast fell on a Wednesday").assertIsDisplayed()
        compose.onAllNodesWithText("Usually silence").assertCountEquals(2)
        compose.onNodeWithContentDescription("Play: Pilot").performClick()
        assertEquals(listOf(70), played)
        compose.onNodeWithText("Night Radio").performClick()
        compose.onNodeWithText("Wednesday Tales").performClick()
        assertEquals(listOf(1, 2), opened)
    }

    @Test
    fun `today's podcast says what Play starts and pauses it while it plays`() {
        show(LocalDate.of(2026, 12, 21), offer(3, "Next one", "Journal Show"), current = 30)
        compose.onNodeWithText("Next one").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pause: Next one").performClick()
        assertEquals(1, toggled)
        assertEquals(emptyList<Int>(), played)
    }

    @Test
    fun `nothing to play means no Play, and a podcast that left the library is only named`() {
        show(LocalDate.of(2026, 12, 24), offer = null, known = emptySet())
        compose.onAllNodesWithContentDescription("Play", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Wednesday Tales").assertHasNoClickAction()
    }

    @Test
    fun `the days stand evenly whatever is in them, and every podcast keeps its touch area`() = evenDays()

    @Test
    fun `larger type keeps the days even`() = evenDays(fontScale = 1.5f)

    @Test
    fun `the head unit keeps the days even`() = evenDays(large = true)

    private fun evenDays(fontScale: Float = 1f, large: Boolean = false) {
        // Monday and Tuesday have two podcasts, Wednesday a note, Friday to Sunday nothing.
        val stats = HomeStats(
            weekdayDays = listOf(20, 18, 19, 17, 18, 3, 2),
            habits = listOf(habit("Early", 4, 4, 1, 1, 0, 0, 0), habit("Late", 4, 4, 2, 1, 0, 0, 0), habit("Noon", 1, 2, 10, 2, 1, 1, 0)),
        )
        show(LocalDate.of(2026, 12, 24), offer(7, "Pilot", "Echo"), known = setOf("Early", "Late", "Noon"), stats = stats, fontScale = fontScale, large = large)
        fun texts(text: String) = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
        val (early, late) = texts("Early") to texts("Late")
        assertEquals(2, late.size)
        val silence = texts("Usually silence")
        val days = listOf(
            early[0].top to late[0].bottom,
            early[1].top to late[1].bottom,
            texts("Noon").single().top to texts("10 of 17 days with this podcast fell on a Wednesday").single().bottom,
            texts("Today the air is open").single().top to texts("Echo").single().bottom,
            texts("Open air").single().let { it.top to it.bottom },
            silence[0].top to silence[0].bottom,
            silence[1].top to silence[1].bottom,
        )
        val density = compose.density.density
        days.zipWithNext { day, next -> assertEquals("$days", 42f, (next.first - day.second) / density, 1f) }
        assertEquals(16f, (late[0].top - early[0].bottom) / density, 1f)
        val rows = compose.onAllNodes(hasClickAction() and hasAnyDescendant(isRowText), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
        assertEquals(6, rows.size)
        rows.forEach { assertTrue("$it", it.height / density >= 47.5f) }
        rows.sortedBy { it.top }.zipWithNext { row, next -> assertTrue(next.top >= row.bottom - 1f) }
    }

    private val isRowText = hasText("Early") or hasText("Late") or hasText("Noon") or hasText("Today the air is open")

    @Test
    fun `next is the unfinished one, then the ones after it, then the newest`() {
        val list = listOf(episode(5), episode(4), episode(3, completed = true), episode(2, completed = true), episode(1))
        assertEquals(4, nextEpisode(list, 4, emptySet())?.episodeId)
        assertEquals(4, nextEpisode(list, 2, emptySet())?.episodeId)
        assertEquals(5, nextEpisode(list, 2, setOf(4))?.episodeId)
        assertEquals(5, nextEpisode(list, null, emptySet())?.episodeId)
        assertEquals(1, nextEpisode(list, 3, setOf(4, 5))?.episodeId)
        assertNull(nextEpisode(listOf(episode(1, completed = true), episode(2, media = "")), 1, emptySet()))
    }

    @Test
    fun `an episode finished here is not offered again before the server says so`() {
        val list = listOf(episode(5), episode(4), episode(3, completed = true))
        fun next(last: Int, completed: Boolean, newer: Boolean) =
            nextEpisode(list.withOwn(mapOf(last to OwnProgress(last, completed, started = true, newer = newer))), last, emptySet())?.episodeId
        assertEquals("finished here after the library was read", 5, next(4, completed = true, newer = true))
        assertEquals("finished here before that", 5, next(4, completed = true, newer = false))
        assertEquals("taken up again here", 3, next(3, completed = false, newer = true))
        assertEquals("finished on another device", 4, next(3, completed = false, newer = false))
    }
}
