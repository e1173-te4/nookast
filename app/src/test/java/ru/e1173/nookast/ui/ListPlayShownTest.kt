package ru.e1173.nookast.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.core.sync.HiddenEpisodes
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.ui.theme.NookastTheme

/** The header's Play starts what the list shows, not the episodes «Hide played» took away (BL-069). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
class ListPlayShownTest {
    @get:Rule
    val compose = createComposeRule()

    private val played = mutableListOf<List<Int>>()
    private val restored = mutableListOf<Int>()

    private fun entry(id: Int, completed: Boolean) = QueueListEntry(
        episodeId = id,
        queuePosition = id,
        episodeTitle = "Episode $id",
        podcastName = "Podcast",
        artworkUrl = null,
        mediaUrl = "https://example.invalid/$id.mp3",
        durationSeconds = 1800,
        listenDurationSeconds = null,
        completed = completed,
        description = null,
        publishedAt = null,
        downloaded = null,
        refreshedAtEpochMs = null,
    )

    /** A [list] of its own per test: the screen's model keeps the first test's Application and its settings. */
    private fun show(list: Int, vararg entries: QueueListEntry, hidden: Set<Int> = emptySet()) = compose.setContent {
        val hiding = HiddenEpisodesUi(HiddenEpisodes(available = true, ids = hidden), restore = { restored += it })
        NookastTheme {
            CompositionLocalProvider(LocalHiddenEpisodes provides hiding) { EpisodeListScreen(
                title = "Feed",
                subtitle = "",
                description = null,
                glyph = {},
                entries = entries.toList(),
                loading = false,
                error = null,
                currentEpisodeId = null,
                isPlaying = false,
                downloadStates = emptyMap(),
                downloadProgress = emptyMap(),
                wide = false,
                largeControls = false,
                actions = EpisodeListActions(
                    onOpen = { _, _ -> },
                    onPlay = { list, index -> played += list.drop(index).map { it.episodeId } },
                    onTogglePlayback = {},
                    onAddToQueue = {},
                    onMarkPlayed = {},
                    onDownload = {},
                    onDeleteDownload = {},
                ),
                playlistId = list,
            ) }
        }
    }

    private fun headerPlay() = compose.onNode(hasText("Play") and hasClickAction())

    private fun hidePlayed() = compose.onNodeWithText("Hide played").performClick().also { compose.waitForIdle() }

    @Test
    fun `Play skips the played episodes the list hides`() {
        show(1, entry(1, completed = true), entry(2, completed = false), entry(3, completed = false))
        headerPlay().performClick()
        hidePlayed()
        headerPlay().performClick()
        assertEquals(listOf(listOf(1, 2, 3), listOf(2, 3)), played)
    }

    @Test
    fun `Play is off when every episode is hidden`() {
        show(2, entry(1, completed = true))
        headerPlay().assertIsEnabled()
        hidePlayed()
        headerPlay().assertIsNotEnabled()
    }

    @Test
    fun `A hidden episode is shown on request and Play still passes it by`() {
        show(3, entry(1, completed = false), entry(2, completed = false), hidden = setOf(1))
        compose.onAllNodesWithText("Episode 1").assertCountEquals(0)
        headerPlay().performClick()

        compose.onNodeWithContentDescription("More for this list").performClick()
        compose.onNodeWithText("Hide «Not going to listen»").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Episode 1").assertCountEquals(1)
        headerPlay().performClick()
        assertEquals(listOf(listOf(2), listOf(2)), played)

        compose.onAllNodesWithContentDescription("More actions")[0].performClick()
        compose.onNodeWithText("Return to the list").performClick()
        assertEquals(listOf(1), restored)
    }

    @Test
    fun `A list with nothing but hidden episodes keeps the way to show them`() {
        show(4, entry(1, completed = false), hidden = setOf(1))
        headerPlay().assertIsNotEnabled()
        compose.onNodeWithContentDescription("More for this list").performClick()
        compose.onNodeWithText("Hide «Not going to listen»").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Episode 1").assertCountEquals(1)
    }
}
