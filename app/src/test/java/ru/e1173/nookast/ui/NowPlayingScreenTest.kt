package ru.e1173.nookast.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.R
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.designsystem.LocalNewYear
import ru.e1173.nookast.designsystem.ThemePalette
import ru.e1173.nookast.player.PlaybackUiState
import ru.e1173.nookast.preferences.AppThemeMode
import ru.e1173.nookast.ui.theme.NookastTheme

/** The whole Now Playing screen: what the player says is shown, and each press asks for its own action. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class NowPlayingScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var playback by mutableStateOf(
        PlaybackUiState(
            isConnected = true,
            currentEpisodeId = 7,
            title = "The first episode",
            podcastName = "The show",
            positionMs = 60_000,
            durationMs = 600_000,
        ),
    )

    private fun text(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)

    private fun show(wide: Boolean = false, playingElsewhere: String? = null, newYear: Boolean = false) {
        compose.setContent {
            NookastTheme(AppThemeMode.DARK, if (newYear) ThemePalette.WINTER else ThemePalette.SIGNATURE) {
                CompositionLocalProvider(LocalNewYear provides newYear) {
                    NowPlayingScreen(
                        playbackState = playback,
                        queueState = QueueUiState(),
                        currentEntry = entry(),
                        podcastDetails = null,
                        podcastDetailsLoading = false,
                        wide = wide,
                        largeControls = false,
                        initialTab = NowPlayingTab.PLAYBACK,
                        onCollapse = { calls += "collapse" },
                        onOpenUpNext = { calls += "up next" },
                        onOpenPodcast = { calls += "podcast" },
                        onTogglePlayback = { calls += "toggle" },
                        onSeekBack = { calls += "back" },
                        onSeekForward = { calls += "forward" },
                        onSeekTo = { calls += "seek" },
                        onRunDiagnostics = {},
                        onPlayEpisode = {},
                        onMoveEpisode = { _, _ -> },
                        onRemoveEpisode = {},
                        onDownloadEpisode = {},
                        onDeleteDownloadEpisode = {},
                        onMarkEpisodePlayed = {},
                        onDownloadCurrent = { calls += "download" },
                        onDeleteCurrentDownload = { calls += "delete" },
                        onMarkPlayed = { calls += "played" },
                        onToggleSaved = { calls += "saved" },
                        playingElsewhere = playingElsewhere,
                        onReturnToPlaying = { calls += "return" },
                    )
                }
            }
        }
    }

    private fun entry() = QueueListEntry(
        episodeId = 7,
        queuePosition = 0,
        episodeTitle = "The first episode",
        podcastName = "The show",
        artworkUrl = null,
        mediaUrl = "https://host.example/7.mp3",
        durationSeconds = 600,
        listenDurationSeconds = 60.0,
        completed = false,
        description = "What it is about",
        publishedAt = "2026-12-01",
        downloaded = false,
        refreshedAtEpochMs = 0,
    )

    private fun press(label: String) = compose.onNodeWithContentDescription(label).performClick()

    @Test
    fun `every transport button asks for its own action`() {
        show()
        press(text(R.string.seek_back_seconds, playback.seekBackSeconds))
        press(text(R.string.play))
        press(text(R.string.seek_forward_seconds, playback.seekForwardSeconds))
        press(text(R.string.add_episode_to_favorites))
        assertEquals(listOf("back", "toggle", "forward", "saved"), calls)
    }

    @Test
    fun `the button follows the player`() {
        show()
        compose.onNodeWithContentDescription(text(R.string.play)).assertIsDisplayed()
        // While playing the screen never comes to rest: the clock is moved by hand.
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { playback = playback.copy(isPlaying = true) }
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        repeat(10) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithContentDescription(text(R.string.pause)).assertIsDisplayed()
        compose.onAllNodes(hasContentDescription(text(R.string.play))).fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }

    @Test
    fun `another episode replaces the title`() {
        show()
        assertEquals(1, titles("The first episode"))
        playback = playback.copy(currentEpisodeId = 8, title = "The second episode")
        assertEquals(0, titles("The first episode"))
        assertEquals(1, titles("The second episode"))
    }

    @Test
    fun `a preview leads back to what plays`() {
        show(playingElsewhere = "Another one")
        compose.onNodeWithContentDescription(text(R.string.preview_play)).performClick()
        compose.onAllNodes(hasText(text(R.string.preview_return), substring = true) or hasContentDescription("Another one", substring = true))[0]
            .performClick()
        assertEquals(listOf("toggle", "return"), calls)
    }

    @Test
    @Config(qualifiers = "w960dp-h600dp-land-xhdpi")
    fun `the wide screen has the same transport`() {
        show(wide = true)
        press(text(R.string.play))
        press(text(R.string.seek_forward_seconds, playback.seekForwardSeconds))
        assertEquals(listOf("toggle", "forward"), calls)
        assertEquals(1, titles("The first episode"))
    }

    private fun titles(title: String): Int {
        compose.waitForIdle()
        return compose.onAllNodes(hasText(title)).fetchSemanticsNodes().size
    }

    /** BL-082: the cover leaves the screen with its tab, and the garland that hangs on it must not throw. */
    @Test
    fun `in the New Year mood the tabs open and close`() {
        compose.mainClock.autoAdvance = false
        show(newYear = true)
        repeat(2) {
            for (tab in listOf(R.string.description_tab, R.string.playback_tab)) {
                compose.onNode(hasText(text(tab)) and hasClickAction()).performClick()
                // Along the slide: the cover passes several places on its way out and back.
                repeat(6) {
                    compose.mainClock.advanceTimeBy(100)
                    compose.onRoot().captureToImage()
                }
            }
        }
        compose.onNodeWithContentDescription(text(R.string.play)).assertIsDisplayed()
    }
}
