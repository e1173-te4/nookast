package ru.e1173.nookast.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.core.sync.HiddenEpisodes
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.remote.QueueLoadError
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookSwipeAction
import ru.e1173.nookast.designsystem.NookSwipeRow
import ru.e1173.nookast.designsystem.NookSwipeTone
import ru.e1173.nookast.offline.EpisodeDownloadState
import ru.e1173.nookast.player.QueueSwipeAction
import ru.e1173.nookast.ui.theme.NookastTheme

/** The Feed's «Inbox | All» and the swipe that acts at once (BL-070). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
class InboxFeedTest {
    @get:Rule
    val compose = createComposeRule()

    private var inbox by mutableStateOf(InboxUiState(known = true, available = true, loaded = true, entries = listOf(entry(1), entry(2), entry(3))))
    private var showAll by mutableStateOf(false)
    private val done = mutableListOf<String>()

    private var hiding = HiddenEpisodesUi()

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
        publishedAt = "2026-12-2$id",
        downloaded = null,
        refreshedAtEpochMs = null,
    )

    private fun show() = compose.setContent {
        NookastTheme {
            CompositionLocalProvider(LocalHiddenEpisodes provides hiding) {
            Box(Modifier.fillMaxSize().background(LocalNookastColors.current.background)) {
                FeedScreen(
                    all = FeedList(listOf(entry(7), entry(8)), shown = 2, refreshing = false, error = null, onRefresh = {}),
                    inbox = inbox,
                    showInbox = inbox.available && !showAll,
                    rows = FeedRows(
                        currentEpisodeId = null,
                        isPlaying = false,
                        downloadStates = mapOf(2 to EpisodeDownloadState.DOWNLOADED),
                        downloadProgress = emptyMap(),
                        wide = false,
                        largeControls = false,
                        actions = EpisodeListActions(
                            onOpen = { _, _ -> },
                            onPlay = { list, index -> done += "play ${list.drop(index).map { it.episodeId }}" },
                            onTogglePlayback = {},
                            onAddToQueue = {},
                            onMarkPlayed = {},
                            onDownload = {},
                            onDeleteDownload = {},
                        ),
                    ),
                    onRetry = { done += "retry" },
                    inboxActions = InboxActions(
                        onQueue = { done += "queue ${it.episodeId}" },
                        onDismiss = { ids ->
                            done += "dismiss $ids"
                            inbox = inbox.copy(entries = inbox.entries.filter { it.episodeId !in ids })
                        },
                        onShowAll = { showAll = it },
                    ),
                )
            }
            }
        }
    }

    private fun drag(text: String, fraction: Float) {
        compose.onNodeWithText(text).performTouchInput {
            swipe(center, center.copy(x = center.x + fraction * 1000f), durationMillis = 300)
        }
        compose.waitForIdle()
    }

    private fun render(name: String) {
        val dir = File("build/agent-renders/inbox").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    // --- The lists ---

    @Test
    fun `the inbox opens first with its count and Play takes only it`() {
        show()
        compose.onNodeWithText("Inbox").assertIsSelected()
        compose.onNodeWithText("3 new").assertIsDisplayed()
        compose.onAllNodesWithText("Hide played").assertCountEquals(0)
        compose.onNode(hasText("Play") and hasClickAction()).performClick()
        assertEquals(listOf("play [1, 2, 3]"), done)
        render("inbox")
    }

    @Test
    fun `All shows the feed and hides played episodes from its menu`() {
        show()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("2 episodes").assertIsDisplayed()
        compose.onNodeWithText("Episode 7").assertIsDisplayed()
        compose.onAllNodesWithText("Hide played").assertCountEquals(0)
        render("all")
        compose.onNodeWithContentDescription("More for this list").performClick()
        compose.onNodeWithText("Hide played").assertIsDisplayed()
        compose.onAllNodesWithText("Dismiss all").assertCountEquals(0)
    }

    @Test
    fun `an older server has the feed as it was`() {
        inbox = InboxUiState(known = true)
        show()
        compose.onAllNodesWithText("Inbox").assertCountEquals(0)
        compose.onNodeWithText("Newest episodes of your podcasts: 2").assertIsDisplayed()
        compose.onNodeWithText("Hide played").assertIsDisplayed()
        compose.onNodeWithText("Episode 7").assertIsDisplayed()
    }

    @Test
    fun `nothing left says so and leads to the whole list`() {
        inbox = inbox.copy(entries = emptyList())
        show()
        compose.onNodeWithText("All caught up").assertIsDisplayed()
        render("empty")
        compose.onNodeWithText("Show all").performClick()
        assertEquals(true, showAll)
    }

    @Test
    fun `a list never read is not all done`() {
        inbox = inbox.copy(entries = emptyList(), loaded = false, error = QueueLoadError.NETWORK)
        show()
        compose.onAllNodesWithText("All caught up").assertCountEquals(0)
        compose.onNodeWithText("Inbox").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(listOf("retry"), done)
    }

    @Test
    fun `asking again after a failed first read is not an empty feed`() {
        inbox = inbox.copy(entries = emptyList(), loaded = false, refreshing = true)
        show()
        inbox = inbox.copy(refreshing = false, error = QueueLoadError.NETWORK)
        compose.waitForIdle()
        inbox = inbox.copy(refreshing = true, error = null)
        compose.waitForIdle()
        compose.onAllNodesWithText(RuntimeEnvironment.getApplication().getString(ru.e1173.nookast.R.string.empty_feed_title)).assertCountEquals(0)
    }

    @Test
    fun `dismiss all asks first`() {
        show()
        compose.onNodeWithContentDescription("More for this list").performClick()
        compose.onNodeWithText("Dismiss all").performClick()
        assertEquals(emptyList<String>(), done)
        compose.onAllNodesWithText("Dismiss all").onLast().performClick()
        assertEquals(listOf("dismiss [1, 2, 3]"), done)
    }

    @Test
    fun `the menu of an episode can dismiss it`() {
        show()
        compose.onAllNodesWithContentDescription("More actions").onFirst().performClick()
        compose.onNodeWithText("Dismiss from inbox").performClick()
        assertEquals(listOf("dismiss [1]"), done)
    }

    // --- Together with «Not listening» (BL-071) ---

    @Test
    fun `the menus offer not listening and the hidden episodes next to their own items`() {
        hiding = HiddenEpisodesUi(HiddenEpisodes(available = true, ids = setOf(8)), hide = { done += "hide $it" })
        show()
        compose.onAllNodesWithContentDescription("More actions").onFirst().performClick()
        compose.onNodeWithText("Dismiss from inbox").assertIsDisplayed()
        compose.onNodeWithText("Not going to listen").performClick()
        assertEquals(listOf("hide 1"), done)
        compose.onNodeWithText("All").performClick()
        compose.onAllNodesWithText("Episode 8").assertCountEquals(0)
        compose.onNodeWithContentDescription("More for this list").performClick()
        compose.onNodeWithText("Hide played").assertIsDisplayed()
        compose.onNodeWithText("Hide «Not going to listen»").performClick()
        compose.onNodeWithText("Episode 8").assertIsDisplayed()
        render("all-hidden")
    }

    @Test
    fun `one line offers undo and the newest action is the one it takes back`() {
        val notices = UndoNotices()
        compose.setContent { NookastTheme { UndoSnackbar(notices, enabled = true) } }
        notices.show(ru.e1173.nookast.R.string.inbox_dismissed) { done += "restore" }
        compose.waitForIdle()
        compose.onNodeWithText("Dismissed").assertIsDisplayed()
        notices.show(ru.e1173.nookast.R.string.episode_hidden_message) { done += "show again" }
        compose.waitForIdle()
        compose.onAllNodesWithText("Dismissed").assertCountEquals(0)
        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        assertEquals(listOf("show again"), done)
        assertEquals(null, notices.current.value)
    }

    // --- Swipes ---

    @Test
    fun `right queues and left dismisses at once`() {
        show()
        drag("Episode 1", 0.7f)
        drag("Episode 2", -0.7f)
        assertEquals(listOf("queue 1", "dismiss [2]"), done)
    }

    @Test
    fun `a short swipe does nothing`() {
        show()
        drag("Episode 1", 0.15f)
        drag("Episode 1", -0.15f)
        assertEquals(emptyList<String>(), done)
    }

    @Test
    fun `a second touch while the row flies out does nothing more`() {
        show()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Episode 1").performTouchInput { swipe(center, center.copy(x = center.x + 700f), durationMillis = 300) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Episode 1").performTouchInput { swipe(center, center.copy(x = center.x - 900f), durationMillis = 100) }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(listOf("queue 1"), done)
    }

    @Test
    fun `the panel under a held swipe names the action`() {
        show()
        compose.onNodeWithText("Episode 1").performTouchInput {
            down(center)
            repeat(10) { moveBy(center.copy(x = -45f, y = 0f)) }
        }
        compose.onNodeWithText("Dismiss").assertIsDisplayed()
        render("swipe")
        compose.onNodeWithText("Episode 1").performTouchInput { up() }
    }

    @Test
    fun `an action nothing takes back waits for its button`() {
        compose.setContent {
            NookastTheme {
                NookSwipeRow(
                    1,
                    null,
                    NookSwipeAction("Delete", NookSwipeTone.DESTRUCTIVE, { _, _ -> }, immediate = false) { done += "delete" },
                    androidx.compose.ui.graphics.RectangleShape,
                ) { Text("Row", Modifier.fillMaxSize()) }
            }
        }
        drag("Row", -0.9f)
        assertEquals(emptyList<String>(), done)
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertEquals(listOf("delete"), done)
        drag("Row", 0.9f)
        assertEquals("no action on that side", listOf("delete"), done)
    }

    @Test
    fun `Up Next acts at once only where it can be taken back`() {
        val states = mutableListOf<Pair<Boolean, Boolean>?>()
        compose.setContent {
            states.clear()
            for (state in listOf(EpisodeDownloadState.NOT_DOWNLOADED, EpisodeDownloadState.DOWNLOADING, EpisodeDownloadState.DOWNLOADED)) {
                states += queueSwipeAction(QueueSwipeAction.DOWNLOAD_OR_DELETE, state) {}?.let { it.immediate to it.leaves }
            }
            for (action in listOf(QueueSwipeAction.REMOVE_FROM_QUEUE, QueueSwipeAction.MARK_PLAYED, QueueSwipeAction.HIDE_EPISODE, QueueSwipeAction.NONE)) {
                states += queueSwipeAction(action, EpisodeDownloadState.NOT_DOWNLOADED) {}?.let { it.immediate to it.leaves }
            }
        }
        compose.waitForIdle()
        assertEquals(listOf(true to false, null, false to false, true to true, false to false, true to true, null), states)
    }
}
