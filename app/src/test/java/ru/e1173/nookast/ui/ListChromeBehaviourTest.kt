package ru.e1173.nookast.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.player.PlaybackUiState
import ru.e1173.nookast.ui.theme.NookastTheme

/**
 * Behaviour checks in place of reference frames (REPOSITORY-POLISH §5, DEC-012, DEC-081): the
 * last row of a list clears the mini-player, and every button of the mini-player and of a row has
 * a spoken name and touch bounds of at least 48 dp (see [assertButtonsNamedAndTouchable] for what
 * that catches); the mini-player's buttons also do not share touch area. No pixels are compared.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
class ListChromeBehaviourTest {
    @get:Rule
    val compose = createComposeRule()

    private val chrome = 140.dp

    private fun entry(id: Int) = QueueListEntry(
        episodeId = id,
        queuePosition = id,
        episodeTitle = "Episode $id",
        podcastName = "Podcast",
        artworkUrl = null,
        mediaUrl = "https://example.invalid/$id.mp3",
        durationSeconds = 1800,
        listenDurationSeconds = null,
        completed = false,
        description = null,
        publishedAt = null,
        downloaded = null,
        refreshedAtEpochMs = null,
    )

    private val noActions = EpisodeListActions({ _, _ -> }, { _, _ -> }, {}, {}, {}, {}, {})

    /** The Feed as the app shows it: the list runs under a band of [chrome] (mini-player and
     *  navigation bar) and learns its height from [LocalBottomInset]. */
    private fun showFeed(count: Int) = compose.setContent {
        NookastTheme {
            Box {
                CompositionLocalProvider(LocalBottomInset provides chrome) {
                    EpisodeListScreen(
                        title = "Feed",
                        subtitle = "",
                        description = null,
                        glyph = {},
                        entries = (1..count).map(::entry),
                        loading = false,
                        error = null,
                        currentEpisodeId = null,
                        isPlaying = false,
                        downloadStates = emptyMap(),
                        downloadProgress = emptyMap(),
                        wide = false,
                        largeControls = false,
                        actions = noActions,
                    )
                }
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(chrome).testTag("chrome"))
            }
        }
    }

    @Test
    fun `the last row of the Feed stops above the mini-player`() {
        showFeed(count = 30)
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Episode 30"))
        compose.waitForIdle()
        val row = compose.onNodeWithText("Episode 30").fetchSemanticsNode().boundsInRoot
        val chromeTop = compose.onNodeWithTag("chrome").fetchSemanticsNode().boundsInRoot.top
        assertTrue("last row ends at ${row.bottom}, the chrome starts at $chromeTop", row.bottom <= chromeTop)
    }

    @Test
    fun `every button of a Feed row is named and big enough to touch`() {
        showFeed(count = 3)
        // Three rows, each with its own Play, and the header's Play.
        assertButtonsNamedAndTouchable(minimum = 6)
    }

    @Test
    fun `every button of the mini-player is named and big enough to touch`() {
        compose.setContent {
            NookastTheme {
                Box(Modifier.size(411.dp, 120.dp)) {
                    MiniPlayerBar(
                        state = PlaybackUiState(isConnected = true, currentEpisodeId = 1, title = "Episode", podcastName = "Podcast"),
                        artworkUrl = "",
                        showSeekButtons = true,
                        largeControls = false,
                        onExpand = {},
                        onTogglePlayback = {},
                        onSeekBack = {},
                        onSeekForward = {},
                        onOpenUpNext = {},
                    )
                }
            }
        }
        // Open, seek back, Play, seek forward, Up next.
        assertButtonsNamedAndTouchable(minimum = 5, separate = true)
    }

    /**
     * The touch target is measured as Compose's assertTouchHeightIsAtLeast does: by the node's touch
     * bounds, which include minimumInteractiveComponentSize and Compose's own widening of small
     * pointer areas to 48 dp. A 40 dp NookButton therefore passes, as it should, and so would a
     * button drawn smaller; what fails is a lowered minimum touch size or a missing name. With
     * [separate], the touch bounds of two buttons may meet but not overlap: Compose gives an overlap
     * to the nearer button, so either one would really take touches in less than 48 dp.
     */
    private fun assertButtonsNamedAndTouchable(minimum: Int, separate: Boolean = false) {
        val buttons = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button), useUnmergedTree = false)
            .fetchSemanticsNodes()
        assertTrue("expected at least $minimum buttons, found ${buttons.size}", buttons.size >= minimum)
        val density = compose.density.density
        val problems = buttons.mapNotNull { node ->
            val name = spokenName(node)
            val width = node.touchBoundsInRoot.width / density
            val height = node.touchBoundsInRoot.height / density
            when {
                name.isBlank() -> "button #${node.id} has no name"
                width < 47.5f || height < 47.5f -> "«$name» takes touches in ${width}x$height dp"
                else -> null
            }
        } + if (separate) overlaps(buttons) else emptyList()
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    private fun overlaps(buttons: List<SemanticsNode>): List<String> = buttons.flatMapIndexed { i, a ->
        buttons.drop(i + 1).mapNotNull { b ->
            val shared = a.touchBoundsInRoot.intersect(b.touchBoundsInRoot)
            if (shared.width > 0.5f && shared.height > 0.5f) "«${spokenName(a)}» and «${spokenName(b)}» share touch area" else null
        }
    }

    private fun spokenName(node: SemanticsNode): String {
        val config = node.config
        val described = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
        val text = config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        return "$described $text".trim()
    }
}
