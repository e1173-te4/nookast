package ru.e1173.nookast.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.player.QueueSwipeAction
import ru.e1173.nookast.preferences.AppThemeMode
import ru.e1173.nookast.ui.theme.NookastTheme

/** The drag in Up Next (user, 24.12.2026): no jump when the row is taken and none when it is let go. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
class QueueDragTest {
    @get:Rule
    val compose = createComposeRule()

    private fun entry(id: Int) = QueueListEntry(
        episodeId = id, queuePosition = id, episodeTitle = "Row $id", podcastName = "Show", artworkUrl = null, mediaUrl = "",
        durationSeconds = 600, listenDurationSeconds = 0.0, completed = false, description = null,
        publishedAt = null, downloaded = null, refreshedAtEpochMs = null,
    )

    private var entries by mutableStateOf((1..5).map(::entry))
    private val moves = mutableListOf<Pair<Int, Int>>()
    private val drops = mutableListOf<Pair<Int, List<Int>>>()
    private val played = mutableListOf<Int>()

    private fun show() {
        compose.setContent {
            NookastTheme(themeMode = AppThemeMode.DARK) {
                Box(Modifier.fillMaxSize()) {
                    UpNextPanel(
                        entries = entries, downloadStates = emptyMap(), downloadProgress = emptyMap(),
                        currentEpisodeId = null, followingEpisodeId = null, largeControls = false, showTitle = false,
                        onPlayEpisode = { played += entries[it].episodeId }, onMoveEpisode = { id, above -> moves += id to above.size; drops += id to above }, onRemoveEpisode = {}, onDownloadEpisode = {},
                        onDeleteDownloadEpisode = {}, onMarkEpisodePlayed = {},
                        swipeStartAction = QueueSwipeAction.NONE, swipeEndAction = QueueSwipeAction.NONE,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun top(id: Int) = compose.onNodeWithText("Row $id").fetchSemanticsNode().boundsInRoot.top

    private fun order() = (1..5).sortedBy(::top)

    private fun frame() = compose.mainClock.advanceTimeByFrame()

    /** Draws the row's grip down by [steps] of [step] pixels, a frame apart, and leaves the finger on it. */
    private fun take(index: Int, steps: Int, step: Float) {
        val grip = compose.onAllNodesWithContentDescription("Reorder episode")[index]
        grip.performTouchInput { down(Offset(centerX, height * 0.8f)) }
        frame()
        repeat(steps) {
            grip.performTouchInput { moveBy(Offset(0f, step)) }
            frame()
        }
    }

    private fun letGo(index: Int) = compose.onAllNodesWithContentDescription("Reorder episode")[index].performTouchInput { up() }

    @Test
    fun `the row follows from where it lies`() {
        show()
        val before = top(1)
        take(0, steps = 3, step = 30f)
        // The touch slop is eaten; the finger was not in the middle of the grip and that must not show.
        assertTrue("moved by ${top(1) - before}", top(1) - before in 0f..90f)
    }

    @Test
    fun `let go it flies home without a jump and waits for the queue in its new place`() {
        show()
        val slots = (1..5).map(::top)
        take(0, steps = 14, step = 30f)
        assertEquals(1, order().indexOf(1).coerceAtMost(1))
        var last = top(1)
        letGo(0)
        val travel = mutableListOf<Float>()
        repeat(80) {
            frame()
            val now = top(1)
            travel += abs(now - last)
            last = now
        }
        assertEquals(1, moves.size)
        val destination = moves.single().second
        assertEquals(slots[destination], top(1), 1f)
        assertTrue("a frame moved it by ${travel.max()}", travel.max() < 60f)
        // The queue has not answered yet: the old order must not come back.
        assertEquals(destination, order().indexOf(1))
        // A row's own news does not bring it back either.
        entries = entries.map { if (it.episodeId == 3) it.copy(listenDurationSeconds = 30.0) else it }
        repeat(10) { frame() }
        assertEquals(destination, order().indexOf(1))
        // The answer changes nothing on screen.
        val placed = (1..5).map(::top)
        entries = entries.toMutableList().apply { add(destination, removeAt(0)) }
        repeat(30) {
            frame()
            assertEquals(placed, (1..5).map(::top))
        }
    }

    @Test
    fun `a move the queue never takes goes back`() {
        show()
        take(0, steps = 14, step = 30f)
        letGo(0)
        compose.mainClock.advanceTimeBy(DROP_WAIT_MS + 1_500)
        assertEquals(listOf(1, 2, 3, 4, 5), order())
        compose.onAllNodes(hasContentDescription("Reorder episode")).assertCountEquals(5)
    }

    /** S105: the queue has not shown the first move yet, and the way back must be written all the same. */
    @Test
    fun `moved away and at once back`() {
        show()
        take(0, steps = 14, step = 30f)
        letGo(0)
        repeat(60) { frame() }
        val away = order().indexOf(1)
        assertTrue(away > 0)
        take(away, steps = 24, step = -30f)
        letGo(away)
        repeat(60) { frame() }
        assertEquals(listOf(1, 1), drops.map { it.first })
        assertEquals(emptyList<Int>(), drops.last().second)
        // The first move shows only now, and does not pull the row away again.
        entries = entries.toMutableList().apply { add(away, removeAt(0)) }
        repeat(5) { frame() }
        assertEquals(listOf(1, 2, 3, 4, 5), order())
    }

    @Test
    fun `a tap right after a drop plays the row under the finger`() {
        show()
        take(0, steps = 14, step = 30f)
        letGo(0)
        repeat(60) { frame() }
        assertEquals(2, order().first())
        compose.onNodeWithText("Row 2").performTouchInput { click() }
        frame()
        assertEquals(listOf(2), played)
    }

    @Test
    fun `the queue changes while the row is held`() {
        show()
        take(3, steps = 7, step = -30f)
        entries = entries.drop(1)
        frame()
        letGo(3)
        repeat(5) { frame() }
        val (id, above) = drops.single()
        assertEquals(4, id)
        // The rows it lies under on screen, the one that has gone included: the queue finds its place by them.
        assertEquals((1..above.size).toList(), above)
    }

    @Test
    fun `a second finger does not take a second row`() {
        show()
        take(0, steps = 14, step = 30f)
        val grip = compose.onAllNodesWithContentDescription("Reorder episode")[4]
        grip.performTouchInput { down(1, Offset(centerX, height * 0.8f)) }
        repeat(14) {
            grip.performTouchInput { moveBy(1, Offset(0f, -30f)) }
            frame()
        }
        grip.performTouchInput { up(1) }
        frame()
        assertEquals(0, drops.size)
        compose.onAllNodesWithContentDescription("Reorder episode")[order().indexOf(1)].performTouchInput { up() }
        frame()
        assertEquals(listOf(1), drops.map { it.first })
    }

    @Test
    fun `an old order is held back, any other one is shown`() {
        val dropped = DroppedOrder(listOf(2, 1, 3), setOf(listOf(1, 2, 3)))
        assertEquals(listOf(2, 1, 3), dropped.applyTo(listOf(entry(1), entry(2), entry(3)))?.map { it.episodeId })
        assertEquals(null, dropped.applyTo(listOf(entry(2), entry(1), entry(3))))
        // Row 9 came while the row was held.
        val joined = DroppedOrder(listOf(2, 1, 3), setOf(listOf(1, 9, 2, 3)))
        assertEquals(listOf(2, 1, 9, 3), joined.applyTo(listOf(entry(1), entry(9), entry(2), entry(3)))?.map { it.episodeId })
        assertEquals(null, dropped.applyTo(listOf(entry(1), entry(3))))
    }
}
