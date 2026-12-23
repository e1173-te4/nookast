package ru.e1173.nookast.ui

import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.SubcomposeSlotReusePolicy
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ru.e1173.nookast.R

/**
 * BL-090: a lazy list prepares its next rows in slices and may stop at any restartable composable.
 * The menu of a row must come out whole wherever it stops; 1.2.8 crashed while scrolling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class EpisodeMenuPausedTest {
    @get:Rule
    val compose = createComposeRule()

    /** Prepares the menu as the prefetch of a lazy list does, stopping at every chance. */
    private fun pausedMenu(onHide: (() -> Unit)?, onRestore: (() -> Unit)?): List<String> {
        val state = SubcomposeLayoutState(SubcomposeSlotReusePolicy(1))
        compose.setContent { SubcomposeLayout(state) { layout(10.dp.roundToPx(), 10.dp.roundToPx()) {} } }
        var menu = emptyList<EpisodeMenuItem>()
        compose.runOnIdle {
            val row = state.createPausedPrecomposition("row") {
                menu = standardEpisodeMenu(
                    downloaded = false,
                    completed = false,
                    onAddToQueue = {},
                    onMarkPlayed = {},
                    onMarkUnplayed = null,
                    onDownload = {},
                    onDeleteDownload = null,
                    onHide = onHide,
                    onRestore = onRestore,
                )
            }
            var slices = 0
            while (!row.isComplete) {
                assertTrue("The row never finished", slices++ < 100)
                row.resume { true }
            }
            row.apply().dispose()
        }
        return menu.map { it.label }
    }

    private fun labels(vararg ids: Int) = ids.map { RuntimeEnvironment.getApplication().getString(it) }

    @Test
    fun `a row prepared in slices keeps the hide item in its place`() {
        assertEquals(
            labels(R.string.add_to_queue, R.string.mark_played_action, R.string.episode_hide, R.string.download_episode),
            pausedMenu(onHide = {}, onRestore = null),
        )
    }

    @Test
    fun `a hidden episode prepared in slices offers its return`() {
        assertEquals(
            labels(R.string.add_to_queue, R.string.mark_played_action, R.string.episode_unhide, R.string.download_episode),
            pausedMenu(onHide = {}, onRestore = {}),
        )
    }
}
