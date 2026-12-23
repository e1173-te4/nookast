package ru.e1173.nookast.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.player.QueueSwipeAction
import ru.e1173.nookast.player.desiredPlaybackOrder
import ru.e1173.nookast.player.followingEpisodeId
import ru.e1173.nookast.player.queueRepeatMode
import ru.e1173.nookast.ui.theme.NookastTheme

/** DP-4.4: an episode outside the queue plays; Up next says so and marks the row the player opens next (DEC-078). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
class QueueOutsideEpisodeTest {
    @get:Rule
    val compose = createComposeRule()

    /** Only TalkBack hears «Next»: on screen the row shows when it begins. */
    private val saysNext = SemanticsMatcher("says Next") { it.config.getOrNull(SemanticsProperties.StateDescription)?.startsWith("Next") == true }

    private fun assertNext(title: String) {
        compose.onNode(hasText(title) and saysNext).assertIsDisplayed()
    }

    private val note = "The current episode is not in the queue"
    private var current by mutableStateOf<Int?>(99)
    private var following by mutableStateOf<Int?>(null)
    private var entries by mutableStateOf(listOf(30, 20, 10).map { entry(it) })

    private fun entry(id: Int, completed: Boolean = false) = QueueListEntry(
        episodeId = id, queuePosition = id, episodeTitle = "Episode $id", podcastName = "Podcast", artworkUrl = null,
        mediaUrl = "https://example.invalid/$id.mp3", durationSeconds = id * 60, listenDurationSeconds = null,
        completed = completed, description = null, publishedAt = null, downloaded = null, refreshedAtEpochMs = null,
    )

    private fun show(besidePlayer: Boolean = false) = compose.setContent {
        NookastTheme {
            UpNextPanel(
                entries = entries, downloadStates = emptyMap(), downloadProgress = emptyMap(),
                currentEpisodeId = current, followingEpisodeId = following,
                largeControls = false, showTitle = false, alignWithDescription = besidePlayer,
                onPlayEpisode = {}, onMoveEpisode = { _, _ -> }, onRemoveEpisode = {}, onDownloadEpisode = {},
                onDeleteDownloadEpisode = {}, onMarkEpisodePlayed = {},
                swipeStartAction = QueueSwipeAction.NONE, swipeEndAction = QueueSwipeAction.NONE,
            )
        }
    }

    /** The answer of a real player holding the playlist the service builds for this queue. */
    private fun playerNext(current: Int, queue: List<Int>, playlist: List<Int>): Int? {
        val order = desiredPlaybackOrder(current, queue, playlist)
        val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<android.content.Context>()).build()
        try {
            player.setMediaItems(order.map { MediaItem.Builder().setMediaId("$it").setUri("https://example.invalid/$it.mp3").build() }, order.indexOf(current), 0L)
            player.repeatMode = queueRepeatMode(order)
            val next = player.followingEpisodeId()
            if (player.repeatMode == Player.REPEAT_MODE_ALL) {
                player.seekToNextMediaItem()
                assertEquals("the marked row is the one the player opens", next.toString(), player.currentMediaItem?.mediaId)
            }
            return next
        } finally {
            player.release()
        }
    }

    @Test
    fun `an episode started outside the queue is followed by the top row`() {
        following = playerNext(99, listOf(30, 20, 10), listOf(99))
        show()
        compose.onNodeWithText(note).assertIsDisplayed()
        assertNext("Episode 30")
        assertEquals(1, compose.onAllNodes(saysNext).fetchSemanticsNodes().size)
    }

    @Test
    fun `an episode removed while it plays is followed by the row under its old place`() {
        following = playerNext(99, listOf(30, 20, 10), listOf(30, 99, 20, 10))
        show()
        compose.onNodeWithText(note).assertIsDisplayed()
        assertNext("Episode 20")
        compose.onNodeWithText("30 min", substring = true).assertIsDisplayed()
    }

    @Test
    fun `nothing is called next when the player has nothing to follow`() {
        entries = listOf(entry(30, completed = true))
        following = playerNext(99, emptyList(), listOf(99))
        assertNull(following)
        show()
        compose.onNodeWithText(note).assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(saysNext).fetchSemanticsNodes().size)
    }

    @Test
    fun `an episode of the queue shows no note and keeps its own next`() {
        current = 20
        // Stale on purpose: in the queue the order on screen decides.
        following = 30
        show()
        compose.onNodeWithText(note).assertDoesNotExist()
        assertNext("Episode 10")
    }

    @Test
    fun `the note appears above the first row of an unscrolled list`() {
        current = 20
        entries = (1..30).map { entry(it) }
        show()
        compose.waitForIdle()
        current = 99
        compose.waitForIdle()
        compose.onNodeWithText(note).assertIsDisplayed()
        // Unclipped: held by key, the list would leave the note half above the edge.
        val noteTop = compose.onNodeWithText(note).getUnclippedBoundsInRoot().top
        assertTrue("note starts at $noteTop", noteTop >= 9.dp)
        val noteBottom = compose.onNodeWithText(note).fetchSemanticsNode().boundsInRoot.bottom
        val rowTop = compose.onNodeWithText("Episode 1").fetchSemanticsNode().boundsInRoot.top
        assertTrue("note ends at $noteBottom, the first row starts at $rowTop", noteBottom <= rowTop)
    }

    @Test
    fun `no note without a current episode, with an empty queue or beside the open player`() {
        current = null
        show(besidePlayer = true)
        compose.onNodeWithText(note).assertDoesNotExist()
        current = 99
        following = 30
        compose.waitForIdle()
        compose.onNodeWithText(note).assertDoesNotExist()
        assertNext("Episode 30")
        entries = emptyList()
        compose.waitForIdle()
        compose.onNodeWithText(note).assertDoesNotExist()
    }
}
