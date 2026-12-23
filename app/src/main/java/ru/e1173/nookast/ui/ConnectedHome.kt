package ru.e1173.nookast.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import ru.e1173.nookast.designsystem.drawCssShadow
import ru.e1173.nookast.designsystem.NookBarItem
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookLensBar
import ru.e1173.nookast.designsystem.focusRing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.drawBehind
import ru.e1173.nookast.designsystem.LocalNookastColors
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlin.math.roundToInt
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import ru.e1173.nookast.R
import ru.e1173.nookast.auth.LoginUiState
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.remote.QueueLoadError
import ru.e1173.nookast.player.PlaybackError
import ru.e1173.nookast.player.PlaybackUiState
import ru.e1173.nookast.player.StreamReachability
import ru.e1173.nookast.player.QueueInsertionPosition
import ru.e1173.nookast.player.QueueSwipeAction
import ru.e1173.nookast.offline.EpisodeDownloadState
import ru.e1173.nookast.preferences.AppThemeMode
import ru.e1173.nookast.preferences.PodcastSortMode
import ru.e1173.nookast.preferences.PodcastViewMode

internal enum class AppDestination(
    val labelResource: Int,
) {
    HOME(R.string.home_title),
    PODCASTS(R.string.podcasts_title),
    FEED(R.string.feed_title),
    QUEUE(R.string.tab_queue),
    SETTINGS(R.string.settings_title),
}

private val PrimaryNavigationDestinations = listOf(
    AppDestination.HOME,
    AppDestination.PODCASTS,
    AppDestination.FEED,
    AppDestination.QUEUE,
)

@Composable
internal fun ConnectedHome(
    destination: AppDestination,
    loginState: LoginUiState,
    queueState: QueueUiState,
    playbackState: PlaybackUiState,
    wide: Boolean,
    touchTarget: Dp,
    largeControls: Boolean,
    onRefresh: () -> Unit,
    onRefreshDashboard: () -> Unit,
    /** Pull to refresh on Home: always refreshes, unlike opening the screen (independent review of audit 4). */
    onPullDashboard: () -> Unit = onRefreshDashboard,
    onRefreshFeed: () -> Unit,
    feedEpisodeCount: Int,
    onOpenSettings: () -> Unit,
    onOpenSearch: () -> Unit = {},
    onPlayEpisode: (Int) -> Unit,
    onMoveEpisode: (Int, Int) -> Unit,
    onRemoveEpisode: (Int) -> Unit,
    onDownloadEpisode: (QueueListEntry) -> Unit,
    onRemoveEpisodeDownload: (Int) -> Unit,
    onDownloadWholeEpisodeChanged: (Boolean) -> Unit,
    onAheadCacheChanged: (Int) -> Unit,
    onSeekBackSecondsChanged: (Int) -> Unit,
    onSeekForwardSecondsChanged: (Int) -> Unit,
    onPlaybackStartQueuePositionChanged: (QueueInsertionPosition) -> Unit,
    onManualQueuePositionChanged: (QueueInsertionPosition) -> Unit,
    onQueueSwipeStartActionChanged: (QueueSwipeAction) -> Unit,
    onQueueSwipeEndActionChanged: (QueueSwipeAction) -> Unit,
    onClearAheadCache: () -> Unit,
    themeMode: AppThemeMode,
    onThemeModeChanged: (AppThemeMode) -> Unit,
    selectedPodcastId: Int?,
    podcastSortMode: PodcastSortMode,
    podcastViewMode: PodcastViewMode,
    collapsedPodcastDescriptions: Set<Int>,
    hidePlayedPodcastIds: Set<Int>,
    onPodcastSortModeChanged: (PodcastSortMode) -> Unit,
    onPodcastViewModeChanged: (PodcastViewMode) -> Unit,
    onPodcastDescriptionCollapsedChanged: (Int, Boolean) -> Unit,
    onPodcastHidePlayedChanged: (Int, Boolean) -> Unit,
    onRefreshPodcasts: () -> Unit,
    onRetryPodcasts: () -> Unit,
    onOpenPodcast: (Int) -> Unit,
    onBackFromPodcast: () -> Unit,
    onPlayPodcastEpisodes: (List<QueueListEntry>, Int) -> Unit,
    onOpenPodcastEpisode: (List<QueueListEntry>, Int) -> Unit,
    onAddPodcastEpisodeToQueue: (QueueListEntry) -> Unit,
    onMarkPodcastEpisodesPlayed: (List<QueueListEntry>) -> Unit,
    onMarkPodcastEpisodesUnplayed: (List<QueueListEntry>) -> Unit,
    onAddPodcastEpisodesToQueueCommitted: (List<QueueListEntry>, (Boolean) -> Unit) -> Unit,
    onMarkPodcastEpisodesPlayedCommitted: (List<QueueListEntry>, (Boolean) -> Unit) -> Unit,
    onMarkPodcastEpisodesUnplayedCommitted: (List<QueueListEntry>, (Boolean) -> Unit) -> Unit,
    onUnsubscribePodcast: (Int) -> Unit,
    onChangeFeedUrl: (Int, String, (FeedUrlChangeResult) -> Unit) -> Unit = { _, _, _ -> },
    onRefreshPodcastFromFeed: (Int, Boolean) -> Unit = { _, _ -> },
    onCloseSettings: () -> Unit,
    onRunDiagnostics: () -> Unit,
    onSignOut: () -> Unit,
    onTogglePlayback: () -> Unit,
    openPlaylistId: Int?,
    onOpenPlaylist: (Int?) -> Unit,
    hiddenPlaylistIds: Set<Int>,
    onLoadPlaylist: (Int) -> Unit,
    onLoadPodcast: (Int) -> Unit = {},
    listsState: EpisodeListsUiState = EpisodeListsUiState(),
    queueContent: @Composable () -> Unit = {},
) {
    val listActions = EpisodeListActions(
        onOpen = onOpenPodcastEpisode,
        onPlay = onPlayPodcastEpisodes,
        onTogglePlayback = onTogglePlayback,
        onAddToQueue = onAddPodcastEpisodeToQueue,
        onMarkPlayed = { entry -> onMarkPodcastEpisodesPlayed(listOf(entry)) },
        onDownload = onDownloadEpisode,
        onDeleteDownload = onRemoveEpisodeDownload,
    )
    when (destination) {
        // A smart playlist opened from the Dashboard (user, 27.10.2026): a list screen with Back.
        AppDestination.HOME -> if (openPlaylistId != null) {
            androidx.compose.runtime.LaunchedEffect(openPlaylistId) { onLoadPlaylist(openPlaylistId) }
            val loaded = listsState.playlistEpisodes[openPlaylistId]
            val summary = queueState.dashboard?.playlists?.firstOrNull { it.playlistId == openPlaylistId }
            val hiddenHere = loaded?.episodes.orEmpty().count { it.episodeId in LocalHiddenEpisodes.current.ids }
            val playlistCount = ((loaded?.total ?: summary?.episodeCount ?: 0) - hiddenHere).coerceAtLeast(0)
            val rulesText = loaded?.rules?.let { playlistRulesText(it) }
            EpisodeListScreen(
                title = loaded?.rules?.name?.takeIf(String::isNotBlank) ?: summary?.name.orEmpty(),
                subtitle = androidx.compose.ui.res.pluralStringResource(
                    R.plurals.dashboard_episode_count,
                    playlistCount,
                    playlistCount,
                ),
                description = listOfNotNull(
                    (loaded?.rules?.description ?: summary?.description)?.takeIf(String::isNotBlank),
                    rulesText?.takeIf(String::isNotBlank),
                ).joinToString("\n\n").ifBlank { null },
                glyph = { PlaylistGlyph(summary?.iconName.orEmpty(), LocalNookastColors.current.onAccent, androidx.compose.ui.Modifier.size(44.dp)) },
                entries = loaded?.episodes.orEmpty(),
                loading = openPlaylistId in listsState.playlistLoading,
                error = listsState.playlistErrors[openPlaylistId],
                currentEpisodeId = playbackState.currentEpisodeId,
                isPlaying = playbackState.isPlaying,
                downloadStates = queueState.downloadStates,
                downloadProgress = queueState.downloadProgress,
                wide = wide,
                largeControls = largeControls,
                actions = listActions,
                onBack = { onOpenPlaylist(null) },
                showArtwork = true,
                playlistId = openPlaylistId,
            )
        } else {
            // A screen of its own on every width; a wide screen only adapts its layout (user, 26.10.2026).
            RefreshWhenOnlineAgain(failed = queueState.dashboardError != null, onRefreshDashboard)
            // Pull to refresh with the screen's own refresh (design audit 4.8).
            ru.e1173.nookast.designsystem.NookPullToRefresh(refreshing = queueState.dashboardRefreshing, onRefresh = onPullDashboard, topInset = LocalTopInset.current) {
                DashboardScreen(
                    state = queueState,
                    wide = wide,
                    largeControls = largeControls,
                    touchTarget = touchTarget,
                    onRefresh = onRefreshDashboard,
                    onOpenSettings = onOpenSettings,
                    onOpenSearch = onOpenSearch,
                    onPlayEpisodes = onPlayPodcastEpisodes,
                    onMarkEpisodePlayed = { entry ->
                        onMarkPodcastEpisodesPlayed(listOf(entry))
                    },
                    onDownloadEpisode = onDownloadEpisode,
                    listActions = listActions,
                    currentEpisodeId = playbackState.currentEpisodeId,
                    isPlaying = playbackState.isPlaying,
                    hiddenPlaylistIds = hiddenPlaylistIds,
                    onOpenPlaylist = { onOpenPlaylist(it) },
                    onOpenPodcast = onOpenPodcast,
                )
            }
        }
        AppDestination.PODCASTS -> {
        RefreshWhenOnlineAgain(failed = queueState.podcastsError != null, onRetryPodcasts)
        // Pull to refresh with the screen's own refresh (design audit 4.8).
        ru.e1173.nookast.designsystem.NookPullToRefresh(refreshing = queueState.podcastsRefreshing, onRefresh = onRefreshPodcasts, topInset = LocalTopInset.current) {
            PodcastScreen(
                state = queueState,
                currentEpisodeId = playbackState.currentEpisodeId,
                isPlaying = playbackState.isPlaying,
                onOpenSearch = onOpenSearch,
                selectedPodcastId = selectedPodcastId,
                sortMode = podcastSortMode,
                viewMode = podcastViewMode,
                collapsedDescriptions = collapsedPodcastDescriptions,
                hidePlayedPodcastIds = hidePlayedPodcastIds,
                wide = wide,
                largeControls = largeControls,
                touchTarget = touchTarget,
                onRefresh = onRefreshPodcasts,
                onSortModeChanged = onPodcastSortModeChanged,
                onViewModeChanged = onPodcastViewModeChanged,
                onDescriptionCollapsedChanged = onPodcastDescriptionCollapsedChanged,
                onHidePlayedChanged = onPodcastHidePlayedChanged,
                onOpenPodcast = onOpenPodcast,
                onBack = onBackFromPodcast,
                onPlayEpisodes = onPlayPodcastEpisodes,
                onOpenEpisode = onOpenPodcastEpisode,
                onDownloadEpisode = onDownloadEpisode,
                onRemoveEpisodeDownload = onRemoveEpisodeDownload,
                onAddToQueue = onAddPodcastEpisodeToQueue,
                onMarkEpisodesPlayed = onMarkPodcastEpisodesPlayed,
                onMarkEpisodesUnplayed = onMarkPodcastEpisodesUnplayed,
                onAddToQueueCommitted = onAddPodcastEpisodesToQueueCommitted,
                onMarkEpisodesPlayedCommitted = onMarkPodcastEpisodesPlayedCommitted,
                onMarkEpisodesUnplayedCommitted = onMarkPodcastEpisodesUnplayedCommitted,
                onUnsubscribe = onUnsubscribePodcast,
                onChangeFeedUrl = onChangeFeedUrl,
                onRefreshFromFeed = onRefreshPodcastFromFeed,
                onLoadPodcast = onLoadPodcast,
            )
        }
        }

        AppDestination.FEED -> {
            val hiddenIds = LocalHiddenEpisodes.current.ids
            val feed = androidx.compose.runtime.remember(listsState.feedEntries, feedEpisodeCount, hiddenIds) {
                listsState.feedEntries.takeOrdinary(feedEpisodeCount, hiddenIds) { it.episodeId }
            }
            FeedRoute(
                all = FeedList(
                    entries = feed,
                    shown = feed.count { it.episodeId !in hiddenIds },
                    refreshing = listsState.feedRefreshing,
                    error = listsState.feedError,
                    onRefresh = onRefreshFeed,
                ),
                rows = FeedRows(
                    currentEpisodeId = playbackState.currentEpisodeId,
                    isPlaying = playbackState.isPlaying,
                    downloadStates = queueState.downloadStates,
                    downloadProgress = queueState.downloadProgress,
                    wide = wide,
                    largeControls = largeControls,
                    actions = listActions,
                ),
            )
        }

        // Up Next as a tab (user, 1.11.2026: Profile had nothing to show).
        AppDestination.QUEUE -> queueContent()

        AppDestination.SETTINGS -> SettingsScreen(
            serverUrl = loginState.serverUrl.orEmpty(),
            queueState = queueState,
            playbackState = playbackState,
            wide = wide,
            largeControls = largeControls,
            touchTarget = touchTarget,
            themeMode = themeMode,
            onClose = onCloseSettings,
            onRefresh = onRefresh,
            onRunDiagnostics = onRunDiagnostics,
            onSignOut = onSignOut,
            onThemeModeChanged = onThemeModeChanged,
            onDownloadWholeEpisodeChanged = onDownloadWholeEpisodeChanged,
            onAheadCacheChanged = onAheadCacheChanged,
            onSeekBackSecondsChanged = onSeekBackSecondsChanged,
            onSeekForwardSecondsChanged = onSeekForwardSecondsChanged,
            onPlaybackStartQueuePositionChanged = onPlaybackStartQueuePositionChanged,
            onManualQueuePositionChanged = onManualQueuePositionChanged,
            onQueueSwipeStartActionChanged = onQueueSwipeStartActionChanged,
            onQueueSwipeEndActionChanged = onQueueSwipeEndActionChanged,
            onClearAheadCache = onClearAheadCache,
        )
    }
}

@Composable
internal fun AppNavigationBar(
    selected: AppDestination,
    onSelected: (AppDestination) -> Unit,
    size: ru.e1173.nookast.designsystem.NookBarSize,
    modifier: Modifier = Modifier,
) {
    // Frosted bar (the caller adds the glass): transparent surface and a hairline on top.
    val hairline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    Surface(
        modifier = modifier.drawBehind { drawLine(hairline, androidx.compose.ui.geometry.Offset.Zero, androidx.compose.ui.geometry.Offset(this.size.width, 0f), 1.dp.toPx()) },
        color = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        // Outline when idle, filled under the lens (audit 3.7).
        val places = PrimaryNavigationDestinations.map { destination ->
            val label = stringResource(destination.labelResource)
            when (destination) {
                AppDestination.HOME -> NookBarItem(NookIcons.Home, NookIcons.HomeFilled, label)
                AppDestination.PODCASTS -> NookBarItem(NookIcons.Library, NookIcons.LibraryFilled, label)
                AppDestination.FEED -> NookBarItem(NookIcons.Feed, NookIcons.FeedFilled, label)
                AppDestination.QUEUE -> NookBarItem(NookIcons.UpNextOutline, NookIcons.UpNextFilled, label)
                AppDestination.SETTINGS -> NookBarItem(NookIcons.Settings, NookIcons.SettingsFilled, label)
            }
        }
        NookLensBar(places, PrimaryNavigationDestinations.indexOf(selected), { onSelected(PrimaryNavigationDestinations[it]) }, size)
    }
}

internal fun PlaybackError.stringResource(): Int = when (this) {
    PlaybackError.CONTROLLER -> R.string.player_error_controller
    PlaybackError.INVALID_MEDIA -> R.string.player_error_invalid_media
    PlaybackError.PLAYBACK -> R.string.player_error_playback
    PlaybackError.SOURCE_MISSING -> R.string.player_error_missing
    PlaybackError.SOURCE_REFUSED -> R.string.player_error_refused
    PlaybackError.UNSUPPORTED -> R.string.player_error_unsupported
    PlaybackError.NO_CONNECTION -> R.string.player_error_no_connection
}

/** A refresh that failed without internet runs again when it returns, so its error does not outlive the label (BL-029). */
@Composable
internal fun RefreshWhenOnlineAgain(failed: Boolean, onRefresh: () -> Unit) {
    val offline = LocalOffline.current
    val wasOffline = androidx.compose.runtime.remember { booleanArrayOf(false) }
    androidx.compose.runtime.LaunchedEffect(offline, failed) {
        if (offline) {
            wasOffline[0] = true
        } else if (wasOffline[0] && failed) {
            // Once: a request begun offline may fail only after the internet is back.
            wasOffline[0] = false
            onRefresh()
        }
    }
}
