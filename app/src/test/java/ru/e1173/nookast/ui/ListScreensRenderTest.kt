package ru.e1173.nookast.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.core.sync.HiddenEpisodes
import ru.e1173.nookast.data.PodcastFreshness
import ru.e1173.nookast.data.local.PodcastSubscriptionEntity
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.remote.PodcastDetails
import ru.e1173.nookast.data.remote.PodcastEpisodeProgress
import ru.e1173.nookast.designsystem.ThemePalette
import ru.e1173.nookast.offline.EpisodeDownloadState
import ru.e1173.nookast.preferences.AppThemeMode
import ru.e1173.nookast.preferences.PodcastSortMode
import ru.e1173.nookast.preferences.PodcastViewMode
import ru.e1173.nookast.ui.theme.NookastTheme

/** The list screens of the redesign for the eyes only: build/agent-renders/lists, no baseline (DEC-012). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-w411dp-h700dp-320dpi", application = android.app.Application::class)
class ListScreensRenderTest {
    @get:Rule
    val compose = createComposeRule()

    private var mode by mutableStateOf(AppThemeMode.DARK)
    private var fontScale by mutableStateOf(1f)
    private var palette by mutableStateOf(ThemePalette.SIGNATURE)

    private fun entry(id: Int, title: String, podcast: String, minutes: Int, heard: Int = 0, completed: Boolean = false, date: String) = QueueListEntry(
        episodeId = id, queuePosition = id, episodeTitle = title, podcastName = podcast, artworkUrl = null, mediaUrl = "",
        durationSeconds = minutes * 60, listenDurationSeconds = heard * 60.0, completed = completed, description = null,
        publishedAt = date, downloaded = null, refreshedAtEpochMs = null,
    )

    private val thisYear = LocalDate.now().year
    private val entries = listOf(
        entry(1, "Christmas Storm, Eisenkot Meets With Trump, Subsidies and more", "Up First", 13, date = "$thisYear-01-20T10:00:00"),
        entry(2, "Как устроены подводные кабели", "Запуск завтра", 90, heard = 35, date = "$thisYear-01-19T10:00:00"),
        entry(3, "Прослушанный выпуск с длинным названием в две строки", "Подлодка", 60, heard = 60, completed = true, date = "$thisYear-01-18T10:00:00"),
        entry(4, "Automation at the speed of Swamp (Friends)", "The Changelog", 100, heard = 20, date = "2025-12-09T10:00:00"),
        entry(5, "Короткий", "Kubernetes Bytes", 55, date = "2025-12-09T10:00:00"),
    )
    private val podcasts = listOf("Up First from NPR", "The Changelog", "My Brother, My Brother And Me: очень длинное имя", "Haunted Cosmos").mapIndexed { i, name ->
        PodcastSubscriptionEntity(
            podcastId = i + 1, name = name, artworkUrl = "", description = "", episodeCount = 100 * (i + 1), episodesPlayed = 30 * i, feedUrl = "", author = "",
            latestEpisodeId = null, lastUpdatedAt = "", refreshedAtEpochMs = 0,
        )
    }

    private fun shots(name: String, sides: androidx.compose.ui.unit.Dp = 11.dp, content: @Composable () -> Unit) {
        compose.setContent {
            NookastTheme(themeMode = mode, palette = palette) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                    LocalPlayingPodcast provides PlayingPodcast("The Changelog", true),
                ) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = sides)) { content() }
                }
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
            val dir = File("build/agent-renders/lists").apply { mkdirs() }
            File(dir, "$name-$look-$theme-$font.png").outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Composable
    private fun Feed(wide: Boolean = false, large: Boolean = false) = FeedScreen(
        all = FeedList(entries, entries.size, false, null) {},
        inbox = InboxUiState(known = true, available = true, loaded = true),
        showInbox = false,
        rows = FeedRows(4, true, mapOf(5 to EpisodeDownloadState.DOWNLOADED), emptyMap(), wide, large, actions),
        onRetry = {},
        inboxActions = InboxActions({}, {}, {}),
    )

    private val actions = EpisodeListActions({ _, _ -> }, { _, _ -> }, {}, {}, {}, {}, {})

    @Composable
    private fun Library(viewMode: PodcastViewMode) = PodcastLibraryPanel(
        onOpenSearch = {}, podcasts = podcasts, freshness = mapOf(4 to PodcastFreshness.QUIET_HALF_YEAR), selectedPodcastId = 1,
        sortMode = PodcastSortMode.entries.first(), viewMode = viewMode, forceCompactList = false, refreshing = false, hasError = false,
        largeControls = false, touchTarget = 48.dp, onRefresh = {}, onSortModeChanged = {}, onViewModeChanged = {}, onOpenPodcast = {},
        showViewToggle = true, framed = false,
    )

    @Test
    fun feed() = shots("feed") { Feed() }

    @Test
    @Config(qualifiers = "ru-w840dp-h700dp-240dpi")
    fun wideFeed() = shots("feed-wide") { Feed(wide = true) }

    @Test
    fun playlist() = shots("playlist", 0.dp) {
        EpisodeListScreen(
            title = "Commuter Mix", subtitle = "321 выпуск", description = "15–45 мин · новые и начатые", glyph = {}, entries = entries, loading = false,
            error = null, currentEpisodeId = 4, isPlaying = true, downloadStates = emptyMap(), downloadProgress = emptyMap(), wide = false,
            largeControls = false, actions = actions, onBack = {}, showArtwork = true, playlistId = 3,
        )
    }

    private val details = PodcastDetails(
        podcastId = 1, name = "Up First from NPR", artworkUrl = "", description = "Главные новости утра за четверть часа. ".repeat(6), author = "NPR", categories = listOf("Новости"),
        episodeCount = 552, episodesPlayed = 3,
        recentEpisodes = List(8) {
            PodcastEpisodeProgress(it + 1, "Christmas Storm, Eisenkot Meets With Trump, Subsidies and more", "$thisYear-01-20T10:00:00", 780, if (it == 1) 400.0 else 0.0, it == 2, "Up First from NPR", cacheKey = "k$it")
        },
    )

    @Composable
    private fun Podcasts(wide: Boolean, large: Boolean = false, viewMode: PodcastViewMode = PodcastViewMode.LIST) = CompositionLocalProvider(LocalTopInset provides 24.dp, LocalStatusBarInset provides 24.dp, LocalHiddenEpisodes provides HiddenEpisodesUi(HiddenEpisodes(available = true))) {
        PodcastScreen(
            state = QueueUiState(podcasts = podcasts, podcastDetailsById = mapOf(1 to details)), selectedPodcastId = 1, sortMode = PodcastSortMode.entries.first(),
            viewMode = viewMode, collapsedDescriptions = emptySet(), wide = wide, largeControls = large, touchTarget = 48.dp, onRefresh = {}, onSortModeChanged = {},
            onViewModeChanged = {}, onDescriptionCollapsedChanged = { _, _ -> }, onOpenPodcast = {}, onBack = {}, onPlayEpisodes = { _, _ -> }, onOpenEpisode = { _, _ -> },
            onDownloadEpisode = {}, onRemoveEpisodeDownload = {}, onAddToQueue = {}, onMarkEpisodesPlayed = {}, onMarkEpisodesUnplayed = {}, onUnsubscribe = {}, onOpenSearch = {},
        )
    }

    @Test
    fun podcastPage() = shots("podcast-page", 0.dp) { Podcasts(wide = false) }

    @Test
    @Config(qualifiers = "ru-w707dp-h773dp-240dpi")
    fun widePodcasts() = shots("podcasts-wide", 0.dp) { Podcasts(wide = true) }

    @Test
    @Config(qualifiers = "ru-w960dp-h1280dp-160dpi")
    fun largeWidePodcasts() = shots("podcasts-large-wide", 0.dp) { Podcasts(wide = true, large = true, viewMode = PodcastViewMode.GRID) }

    @Test
    fun podcastGrid() = shots("podcasts-grid") { Library(PodcastViewMode.GRID) }

    @Test
    fun podcastList() = shots("podcasts-list") { Library(PodcastViewMode.LIST) }
}
