package ru.e1173.nookast.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.player.QueueSwipeAction
import ru.e1173.nookast.preferences.AppThemeMode
import ru.e1173.nookast.ui.theme.NookastTheme

/** The queue's rows: the menu behind the grip, «not going to listen» and the pictures for the eyes (DEC-098). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
class QueueRowUiTest {
    @get:Rule
    val compose = createComposeRule()

    private var mode by mutableStateOf(AppThemeMode.DARK)
    private var fontScale by mutableStateOf(1f)
    private val hidden = mutableListOf<Int>()

    private fun entry(id: Int, title: String, podcast: String, minutes: Int, heard: Int = 0, completed: Boolean = false) = QueueListEntry(
        episodeId = id, queuePosition = id, episodeTitle = title, podcastName = podcast, artworkUrl = null, mediaUrl = "",
        durationSeconds = minutes * 60, listenDurationSeconds = heard * 60.0, completed = completed, description = null,
        publishedAt = null, downloaded = null, refreshedAtEpochMs = null,
    )

    private val entries = listOf(
        entry(1, "Как устроены подводные кабели и кто их чинит", "Запуск завтра", 90, heard = 35),
        entry(2, "Короткий выпуск", "Радио-Т", 42),
        entry(3, "Длинное название, которое точно займёт две строки и ещё немного", "Очень длинное имя подкаста о технологиях", 125, heard = 60),
        entry(4, "Прослушанный выпуск", "Подлодка", 60, heard = 60, completed = true),
        entry(5, "Kubernetes in Production", "Kubernetes Bytes", 55),
    )

    private fun show(large: Boolean = false) = compose.setContent {
        NookastTheme(themeMode = mode) {
            CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalHiddenEpisodes provides HiddenEpisodesUi(ru.e1173.nookast.core.sync.HiddenEpisodes(available = true), queued = (1..5).toSet(), current = 1, hide = { hidden += it }),
            ) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    UpNextPanel(
                        entries = entries, downloadStates = emptyMap(), downloadProgress = emptyMap(),
                        currentEpisodeId = 1, followingEpisodeId = 2, isPlaying = true, largeControls = large, showTitle = true,
                        onPlayEpisode = {}, onMoveEpisode = { _, _ -> }, onRemoveEpisode = {}, onDownloadEpisode = {},
                        onDeleteDownloadEpisode = {}, onMarkEpisodePlayed = {},
                        swipeStartAction = QueueSwipeAction.NONE, swipeEndAction = QueueSwipeAction.HIDE_EPISODE,
                    )
                }
            }
        }
    }

    @Test
    fun `a tap on the grip opens the menu and hides a waiting episode, not the current one`() {
        show()
        compose.onAllNodesWithContentDescription("Reorder episode").onFirst().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Not going to listen").assertDoesNotExist()
        compose.onNodeWithText("Remove").performClick()
        compose.onAllNodesWithContentDescription("Reorder episode").onLast().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Not going to listen").performClick()
        compose.waitForIdle()
        assertEquals(listOf(5), hidden)
    }

    private fun render(name: String) {
        for (theme in listOf(AppThemeMode.LIGHT, AppThemeMode.DARK)) for (font in listOf(1f, 1.5f)) {
            mode = theme
            fontScale = font
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(2_000)
            compose.waitForIdle()
            val dir = File("build/agent-renders/queue").apply { mkdirs() }
            File(dir, "$name-$theme-$font.png").outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    /** For the eyes only: build/agent-renders/queue, no baseline (DEC-012). */
    @Test
    @Config(qualifiers = "ru-w411dp-h640dp-320dpi")
    fun `render the phone`() {
        show()
        render("phone")
    }

    @Test
    @Config(qualifiers = "ru-w520dp-h760dp-240dpi")
    fun `render the large controls`() {
        show(large = true)
        render("large")
    }
}
