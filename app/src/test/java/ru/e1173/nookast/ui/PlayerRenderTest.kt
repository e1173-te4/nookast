package ru.e1173.nookast.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.core.sync.EpisodeLabel
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.designsystem.DockBoost
import ru.e1173.nookast.designsystem.DockDownloadState
import ru.e1173.nookast.designsystem.DockReturn
import ru.e1173.nookast.designsystem.DockShelf
import ru.e1173.nookast.designsystem.NookActionDock
import ru.e1173.nookast.designsystem.NookBarSize
import ru.e1173.nookast.designsystem.ThemePalette
import ru.e1173.nookast.player.PlaybackChapter
import ru.e1173.nookast.player.PlaybackUiState
import ru.e1173.nookast.preferences.AppThemeMode
import ru.e1173.nookast.ui.theme.NookastTheme
import java.io.File

/** The player of the redesign for the eyes only: build/agent-renders/player, no baseline (DEC-012). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-w360dp-h780dp-320dpi", application = android.app.Application::class)
class PlayerRenderTest {
    @get:Rule
    val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private var mode by mutableStateOf(AppThemeMode.DARK)
    private var fontScale by mutableStateOf(1f)
    private var palette by mutableStateOf(ThemePalette.SIGNATURE)
    private val top = 24.dp

    private fun entry(id: Int, title: String) = QueueListEntry(
        episodeId = id, queuePosition = id, episodeTitle = title, podcastName = "The Changelog: Software Development, Open Source", artworkUrl = null,
        mediaUrl = "", durationSeconds = 8_700, listenDurationSeconds = 3_900.0, completed = false, description = "О чём этот выпуск. ".repeat(12),
        publishedAt = "2026-05-13T10:00:00", downloaded = null, refreshedAtEpochMs = null,
    )

    private val chapters = List(44) {
        PlaybackChapter(startTimeMs = it * 180_000L, endTimeMs = null, title = if (it % 3 == 0) "What tools like Swamp mean for the future of automation" else "Adam tries Swamp live")
    }
    private val playback = PlaybackUiState(
        isConnected = true, currentEpisodeId = 1, title = "Automation at the speed of Swamp (Friends)", podcastName = "The Changelog: Software Development, Open Source",
        positionMs = 3_911_000, durationMs = 8_700_000, feedChapters = chapters, mediaSizeBytes = 210_000_000,
    )

    private fun shots(name: String, content: @Composable () -> Unit) {
        compose.setContent {
            NookastTheme(themeMode = mode, palette = palette) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale), LocalTopInset provides top, LocalStatusBarInset provides 24.dp, content = content)
            }
        }
        for ((theme, font, look) in listOf(
            Triple(AppThemeMode.DARK, 1f, ThemePalette.SIGNATURE), Triple(AppThemeMode.LIGHT, 1f, ThemePalette.SIGNATURE),
            Triple(AppThemeMode.DARK, 1.5f, ThemePalette.SIGNATURE), Triple(AppThemeMode.DARK, 1f, ThemePalette.WINTER), Triple(AppThemeMode.LIGHT, 1f, ThemePalette.WINTER),
        )) {
            palette = look
            mode = theme
            fontScale = font
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(2_000)
            compose.waitForIdle()
            val dir = File("build/agent-renders/player").apply { mkdirs() }
            File(dir, "$name-$look-$theme-$font.png").outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Composable
    private fun Player(tab: NowPlayingTab, wide: Boolean = false, large: Boolean = false) = NowPlayingScreen(
        playbackState = playback,
        queueState = QueueUiState(entries = listOf(entry(1, playback.title), entry(2, "Episode 939"), entry(3, "A Thin Place? The San Luis Valley! (S8, E7)"))),
        currentEntry = entry(1, playback.title).copy(episodeTitle = "Automation at the speed of Swamp (S8, E7)"), podcastDetails = null, podcastDetailsLoading = false, wide = wide, largeControls = large, initialTab = tab,
        onCollapse = {}, onOpenUpNext = {}, onOpenPodcast = {}, onTogglePlayback = {}, onSeekBack = {}, onSeekForward = {}, onSeekTo = {}, onRunDiagnostics = {},
        onPlayEpisode = {}, onMoveEpisode = { _, _ -> }, onRemoveEpisode = {}, onDownloadEpisode = {}, onDeleteDownloadEpisode = {}, onMarkEpisodePlayed = {},
        onDownloadCurrent = {}, onDeleteCurrentDownload = {}, onMarkPlayed = {}, shelf = DockShelf("Не буду слушать", true, {}),
    )

    @Test
    fun player() = shots("player") { Player(NowPlayingTab.PLAYBACK) }

    @Test
    fun about() = shots("about") { Player(NowPlayingTab.DESCRIPTION) }

    @Test
    @Config(qualifiers = "ru-w737dp-h805dp-240dpi")
    fun foldQueue() = shots("fold-queue") { Player(NowPlayingTab.PLAYBACK, wide = true) }

    @Test
    @Config(qualifiers = "ru-w737dp-h805dp-240dpi")
    fun foldAbout() = shots("fold-about") { Player(NowPlayingTab.DESCRIPTION, wide = true) }

    @Test
    @Config(qualifiers = "ru-w800dp-h1067dp-240dpi")
    fun car() = shots("car") { Player(NowPlayingTab.PLAYBACK, wide = true, large = true) }

    @Test
    @Config(qualifiers = "ru-w800dp-h300dp-240dpi")
    fun bars() = shots("bars") {
        Column(Modifier.background(MaterialTheme.colorScheme.background).padding(vertical = 20.dp), Arrangement.spacedBy(20.dp)) {
            AppNavigationBar(AppDestination.FEED, {}, NookBarSize.PHONE, Modifier.width(346.dp))
            AppNavigationBar(AppDestination.FEED, {}, NookBarSize.WIDE, Modifier.width(737.dp))
            AppNavigationBar(AppDestination.HOME, {}, NookBarSize.CAR, Modifier.width(800.dp))
        }
    }

    @Test
    fun docks() = shots("docks") {
        Column(Modifier.background(MaterialTheme.colorScheme.background).padding(20.dp), Arrangement.spacedBy(20.dp)) {
            Dock()
            Dock(DockDownloadState.DOWNLOADING, 0.4f)
            Dock(DockDownloadState.DOWNLOADED, db = 4)
            Dock(returning = DockReturn("Вернуть", android.os.SystemClock.elapsedRealtime() + 6_000, 8_000) {})
            Dock(played = true)
            Dock(db = 4, expanded = true)
            CompositionLocalProvider(LocalEpisodeLabels provides mapOf(1 to listOf(EpisodeLabel("Вечером", "#ff0000")))) {
                PlayerMoreRows(1, "The Changelog", 1f, {}, {}, {}, {})
            }
        }
    }

    @Composable
    private fun Dock(state: DockDownloadState = DockDownloadState.IDLE, progress: Float? = null, played: Boolean = false, db: Int = 0, expanded: Boolean = false, returning: DockReturn? = null) =
        NookActionDock(
            downloadState = state, downloadProgress = progress, downloadLabel = "Скачать", downloadEnabled = true, playedLabel = "Прослушано", played = played,
            onDownload = {}, onPlayed = {}, modifier = Modifier.width(320.dp),
            boost = DockBoost(db, 30, if (db == 0) "Выкл." else "+$db дБ", "Усиление", expanded, {}, {}, "Настроить", "Готово"),
            shelf = DockShelf("Не буду слушать", true, {}, returning), moreLabel = "Ещё", onMore = {},
        )
}
