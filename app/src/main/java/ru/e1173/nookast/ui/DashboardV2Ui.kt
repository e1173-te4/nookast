package ru.e1173.nookast.ui

import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.nookCard
import ru.e1173.nookast.designsystem.focusRing
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.remember
import ru.e1173.nookast.designsystem.snowDusted
import ru.e1173.nookast.designsystem.LocalNookastColors
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.compositeOver
import ru.e1173.nookast.offline.EpisodeDownloadState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import ru.e1173.nookast.R
import ru.e1173.nookast.data.local.DashboardContinueLocalEntry
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.remote.DashboardEpisode
import ru.e1173.nookast.data.remote.DashboardPlaylist
import ru.e1173.nookast.offline.LocalDownloadedEpisode

private val DashboardSectionShape = ru.e1173.nookast.designsystem.NookShapes.l
private val DashboardTileShape = ru.e1173.nookast.designsystem.NookShapes.m

private enum class DashboardProfile { PHONE, FOLD, JAECOO }

private data class DashboardDimensions(
    val sectionGap: Dp,
    val tileGap: Dp,
    val smartTileHeight: Dp,
    val mainRowHeight: Dp,
    val bottomRowHeight: Dp,
    val artworkSize: Dp,
    val collapsedContinueRows: Int,
)

private fun dashboardDimensions(profile: DashboardProfile) = when (profile) {
    DashboardProfile.PHONE -> DashboardDimensions(
        12.dp, 9.dp, 76.dp, 0.dp, 0.dp, 48.dp, 3,
    )
    DashboardProfile.FOLD -> DashboardDimensions(
        12.dp, 10.dp, 72.dp, 350.dp, 196.dp, 54.dp, 4,
    )
    DashboardProfile.JAECOO -> DashboardDimensions(
        18.dp, 14.dp, 104.dp, 520.dp, 340.dp, 76.dp, 4,
    )
}

internal data class DashboardContinueItem(
    val entry: QueueListEntry,
    val lastListenedAtEpochMs: Long,
    val progressFraction: Float,
)

/** Keeps only locally timestamped, started, incomplete episodes; never sorts by progress. */
internal fun selectDashboardContinueEpisodes(
    source: List<DashboardContinueLocalEntry>,
): List<DashboardContinueItem> = source
    .asSequence()
    .filter { it.episodeId > 0 && it.positionMs > 0L && !it.progressCompleted }
    .filter { item ->
        val durationMs = item.durationMs
            ?: item.durationSeconds.takeIf { it > 0 }?.times(1_000L)
        durationMs == null || item.positionMs < durationMs
    }
    .sortedByDescending(DashboardContinueLocalEntry::lastListenedAtEpochMs)
    .distinctBy(DashboardContinueLocalEntry::episodeId)
    .take(13)
    .mapIndexed { index, item ->
        val durationMs = item.durationMs
            ?: item.durationSeconds.takeIf { it > 0 }?.times(1_000L)
        DashboardContinueItem(
            entry = QueueListEntry(
                episodeId = item.episodeId,
                queuePosition = index,
                episodeTitle = item.episodeTitle,
                podcastName = item.podcastName,
                artworkUrl = item.artworkUrl,
                mediaUrl = item.mediaUrl,
                durationSeconds = durationMs?.div(1_000L)?.toInt() ?: item.durationSeconds,
                listenDurationSeconds = item.positionMs / 1_000.0,
                completed = false,
                description = item.description,
                publishedAt = item.publishedAt,
                downloaded = item.downloaded,
                refreshedAtEpochMs = item.refreshedAtEpochMs,
            ),
            lastListenedAtEpochMs = item.lastListenedAtEpochMs,
            progressFraction = if (durationMs != null && durationMs > 0L) {
                (item.positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
            } else {
                0f
            },
        )
    }
    .toList()

@Composable
internal fun DashboardScreen(
    state: QueueUiState,
    wide: Boolean,
    largeControls: Boolean,
    touchTarget: Dp,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSearch: () -> Unit = {},
    onPlayEpisodes: (List<QueueListEntry>, Int) -> Unit,
    onMarkEpisodePlayed: (QueueListEntry) -> Unit,
    onDownloadEpisode: (QueueListEntry) -> Unit,
    listActions: EpisodeListActions,
    currentEpisodeId: Int?,
    isPlaying: Boolean,
    hiddenPlaylistIds: Set<Int>,
    onOpenPlaylist: (Int) -> Unit,
    onOpenPodcast: (Int) -> Unit = {},
) {
    val dashboard = state.dashboard
    val hiddenIds = LocalHiddenEpisodes.current.ids
    val continueItems = rememberStableOrder(
        selectDashboardContinueEpisodes(state.dashboardContinueEntries.filterNot { it.episodeId in hiddenIds }),
        key = { it.entry.episodeId },
    )
    val continueQueue = continueItems.map(DashboardContinueItem::entry)
    val savedQueue = dashboard?.savedEpisodes.orEmpty().mapIndexed { index, episode -> episode.toQueueEntry(index) }
    val downloadQueue = state.localDownloads.mapIndexed { index, episode -> episode.toQueueEntry(index) }
    val playlists = dashboard?.playlists.orEmpty().filterNot { it.playlistId in hiddenPlaylistIds }
    var continueExpanded by rememberSaveable { mutableStateOf(false) }
    val loading = state.dashboardRefreshing && dashboard == null
    val today = rememberToday()
    val homeStatsModel: HomeStatsViewModel = viewModel()
    val homeStats by homeStatsModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(today) { homeStatsModel.setToday(today) }
    LaunchedEffect(dashboard?.refreshedAtEpochMs) { dashboard?.let { homeStatsModel.refresh(it.refreshedAtEpochMs) } }
    val podcastIdOf = remember(state.podcasts) { { name: String -> state.podcasts.named(name)?.podcastId } }

    val header: @Composable () -> Unit = {
        DashboardHeader(
            refreshing = state.dashboardRefreshing,
            pending = state.pendingProgressCount + state.pendingQueueCount +
                state.pendingPodcastCount + state.pendingSavedEpisodeCount > 0,
            failed = state.dashboardError != null,
            touchTarget = touchTarget,
            large = largeControls,
            onRefresh = onRefresh,
            onOpenSettings = onOpenSettings,
            onOpenSearch = onOpenSearch,
        )
    }
    val playlistsSection: @Composable () -> Unit = {
        DashboardSmartPlaylists(playlists, loading, largeControls, onOpenPlaylist)
    }
    val analyticsSection: @Composable () -> Unit = {
        HomeStatsSections(
            state = homeStats,
            week = dashboard?.analytics,
            comparisonSeed = LocalTabVisit.current,
            large = largeControls,
            withAirtime = !wide,
            currentEpisodeId = currentEpisodeId,
            isPlaying = isPlaying,
            podcastIdOf = podcastIdOf,
            onOpenPodcast = onOpenPodcast,
            actions = listActions,
        )
    }
    val continueSection: @Composable () -> Unit = {
        DashboardEpisodeSection(
            title = stringResource(R.string.dashboard_continue_listening),
            emptyText = R.string.dashboard_continue_empty,
            entries = if (continueExpanded) continueQueue else continueQueue.take(3),
            allEntries = continueQueue,
            action = if (continueQueue.size > 3) {
                stringResource(if (continueExpanded) R.string.dashboard_collapse else R.string.dashboard_all)
            } else {
                null
            },
            onAction = { continueExpanded = !continueExpanded },
            actionExpanded = continueExpanded,
            state = state,
            currentEpisodeId = currentEpisodeId,
            isPlaying = isPlaying,
            largeControls = largeControls,
            actions = listActions,
        )
    }
    val listsSection: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
            DashboardEpisodeSection(
                title = stringResource(R.string.dashboard_liked),
                emptyText = R.string.dashboard_liked_empty,
                entries = savedQueue.take(3),
                allEntries = savedQueue,
                state = state,
                currentEpisodeId = currentEpisodeId,
                isPlaying = isPlaying,
                largeControls = largeControls,
                actions = listActions,
            )
            DashboardEpisodeSection(
                title = stringResource(R.string.dashboard_downloaded),
                emptyText = R.string.dashboard_downloaded_empty,
                entries = downloadQueue.take(3),
                allEntries = downloadQueue,
                state = state,
                currentEpisodeId = currentEpisodeId,
                isPlaying = isPlaying,
                largeControls = largeControls,
                actions = listActions,
                downloadedAll = true,
            )
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        header()
        // The sections wait, invisible, until the cache, the continue list and the downloads are read,
        // then fade in at their final size (user, 29.10.2026: the screen jumped as they arrived).
        val shown by androidx.compose.animation.core.animateFloatAsState(
            if (state.dashboardLocalReady && homeStats.ready) 1f else 0f,
            ru.e1173.nookast.designsystem.NookMotion.standard(),
            label = "dashboardShown",
        )
        Column(
            Modifier.graphicsLayer { alpha = shown },
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
        state.dashboardError?.takeIf { dashboard == null }?.let {
            DashboardMessage(stringResource(R.string.dashboard_error_no_cache))
        }
        // «Continue listening» comes first (DEC-090).
        if (wide) {
            // A wide screen adapts the same screen: two columns (user, 26.10.2026).
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    continueSection()
                    listsSection()
                    // Both columns carry the statistics, or the left one would end long before the right.
                    homeStats.stats?.let { HomeAirtime(it, dashboard?.analytics, LocalTabVisit.current, largeControls) }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    playlistsSection()
                    analyticsSection()
                }
            }
        } else {
            continueSection()
            playlistsSection()
            analyticsSection()
            listsSection()
        }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/**
 * Keeps the order of [items] while the screen is shown (APK-3.6 review: «Continue listening» jumped
 * whenever a position was saved and re-sorted the list). New items join on top, gone ones leave.
 */
@Composable
private fun <T> rememberStableOrder(items: List<T>, key: (T) -> Any): List<T> {
    var order by remember { mutableStateOf(items.map(key)) }
    val byKey = items.associateBy(key)
    val kept = order.filter { it in byKey }
    val added = items.map(key).filterNot { it in kept }
    val next = added + kept
    if (next != order) order = next
    return next.mapNotNull { byKey[it] }
}

@Composable
internal fun DashboardHeader(
    refreshing: Boolean,
    pending: Boolean,
    failed: Boolean,
    touchTarget: Dp,
    large: Boolean,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSearch: () -> Unit = {},
) {
    val colors = LocalNookastColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The sync status takes the tagline's own line, cross-fading with it (user, 31.10.2026: a
        // status capsule beside the title squeezed it and made the header jump). The antenna
        // button did nothing visible (APK-3.6 review); a tap on the status retries the sync.
        val status = when {
            refreshing -> R.string.dashboard_status_refreshing
            // Nothing to retry without internet: the plain words, and the line goes back by itself (BL-029).
            LocalOffline.current -> R.string.src_pill_offline
            failed -> R.string.dashboard_status_offline
            pending -> R.string.dashboard_status_pending
            else -> null
        }
        Column(Modifier.weight(1f)) {
            ru.e1173.nookast.designsystem.NookScreenTitle(stringResource(R.string.app_name), scale = if (large) 1.25f else 1f)
            androidx.compose.animation.Crossfade(status, label = "dashboardStatus") { shown ->
                if (shown == null) {
                    Text(
                        text = stringResource(R.string.app_tagline),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Row(
                        Modifier
                            .clip(ru.e1173.nookast.designsystem.NookShapes.xs)
                            .then(
                                if (shown == R.string.src_pill_offline) Modifier else Modifier.clickable(enabled = !refreshing, role = Role.Button, onClick = onRefresh),
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (shown == R.string.dashboard_status_refreshing) {
                            CircularProgressIndicator(Modifier.size(10.dp), strokeWidth = 1.5.dp, color = colors.textSecondary)
                        } else {
                            Box(Modifier.size(7.dp).background(if (shown != R.string.dashboard_status_pending) ru.e1173.nookast.designsystem.NookFixedColors.alertCoral(false) else ru.e1173.nookast.designsystem.NookFixedColors.Amber, CircleShape))
                        }
                        Text(
                            stringResource(shown),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        // Search and add (user, 1.11.2026): a round glass button beside Settings, as iOS puts the
        // toolbar actions of a large title together on its trailing side.
        val disc = if (large) 50.dp else 38.dp
        ru.e1173.nookast.designsystem.NookHeaderDisc(
            ru.e1173.nookast.designsystem.NookIcons.Search,
            stringResource(R.string.dashboard_search),
            onOpenSearch,
            discSize = disc,
            // Calm, as Settings beside it: colour is for what acts (DEC-098).
            tint = colors.textPrimary,
            iconSize = if (large) 24.dp else 18.dp,
        )
        ru.e1173.nookast.designsystem.NookHeaderDisc(
            icon = null,
            contentDescription = stringResource(R.string.settings_title),
            onClick = onOpenSettings,
            discSize = disc,
        ) {
            DashboardSettingsGlyph(Modifier.size(if (large) 24.dp else 18.dp))
        }
    }
}

@Composable
internal fun DashboardSmartPlaylists(
    playlists: List<DashboardPlaylist>,
    loading: Boolean,
    large: Boolean,
    onOpen: (Int) -> Unit,
) = BoxWithConstraints {
    val columns = playlistColumns(constraints.maxWidth, playlists.map { it.title() }, playlists.mapNotNull { it.countLine() }, large)
    Column(verticalArrangement = Arrangement.spacedBy(TILE_GAP)) {
        DashboardSectionHeader(stringResource(R.string.dashboard_smart_playlists))
        when {
            // First load with nothing cached: placeholders of the tiles (design audit 5.4).
            loading -> repeat(2) {
                Row(horizontalArrangement = Arrangement.spacedBy(TILE_GAP)) {
                    repeat(columns) { ru.e1173.nookast.designsystem.NookSkeletonBlock(if (large) 96.dp else 78.dp, Modifier.weight(1f)) }
                }
            }
            playlists.isEmpty() -> DashboardEmpty(R.string.dashboard_playlists_empty)
            // Every playlist is shown (user, 27.10.2026); Settings can hide some.
            else -> playlists.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(TILE_GAP)) {
                    row.forEach { playlist ->
                        DashboardPlaylistCard(playlist, large, onClick = { onOpen(playlist.playlistId) }, modifier = Modifier.weight(1f))
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/**
 * Tiles keep at least ~190 dp so names stay readable; a wide column gets more of them. Larger type, the
 * profile of large controls included, takes columns away until the longest word of the names and every count
 * are whole in their tiles (BL-096); usual type keeps the grid. In pixels, rounded as the layout rounds them.
 */
@Composable
private fun playlistColumns(widthPx: Int, names: List<String>, counts: List<AnnotatedString>, large: Boolean): Int {
    val density = LocalDensity.current
    val usual = with(density) { widthPx / (if (large) 230.dp else 190.dp).toPx() }.toInt().coerceIn(2, 4)
    if (density.fontScale <= 1f) return usual
    val measurer = rememberTextMeasurer()
    val nameStyle = ru.e1173.nookast.designsystem.NookType.rowTitle
    val countStyle = ru.e1173.nookast.designsystem.NookType.bodySmall
    val widest = remember(names, counts, nameStyle, countStyle, density, measurer) {
        val words = names.flatMap { it.split(' ') }.map { measurer.measure(it, nameStyle, softWrap = false, maxLines = 1).size.width }
        val lines = counts.map { measurer.measure(it, countStyle, softWrap = false, maxLines = 1).size.width }
        (words + lines).maxOrNull() ?: 0
    }
    return with(density) {
        val gap = TILE_GAP.roundToPx()
        val beside = TILE_PADDING.roundToPx() * 2 + tileGlyph(large).roundToPx() + gap
        (usual downTo 2).firstOrNull { (widthPx - gap * (it - 1)) / it - beside >= widest } ?: 1
    }
}

private val TILE_GAP = 10.dp
private val TILE_PADDING = 12.dp

private fun tileGlyph(large: Boolean) = if (large) 48.dp else 38.dp

@Composable
private fun DashboardPlaylist.title() = name.ifBlank { stringResource(R.string.dashboard_unnamed_playlist) }

@Composable
private fun DashboardPlaylist.countLine() = episodeCount?.let {
    ru.e1173.nookast.designsystem.quietUnits(pluralStringResource(R.plurals.dashboard_episode_count, it, it), LocalNookastColors.current.textPrimary)
}

@Composable
private fun DashboardPlaylistCard(
    playlist: DashboardPlaylist,
    large: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val colors = LocalNookastColors.current
    val shape = ru.e1173.nookast.designsystem.NookShapes.l
    Row(
        modifier
            .snowDusted(ru.e1173.nookast.designsystem.NookShapes.lRadius, seed = playlist.playlistId)
            .nookCard(radius = ru.e1173.nookast.designsystem.NookShapes.lRadius)
            .focusRing(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(TILE_PADDING),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TILE_GAP),
    ) {
        Box(
            Modifier.size(tileGlyph(large)).background(colors.accent.copy(alpha = 0.14f), ru.e1173.nookast.designsystem.NookShapes.m),
            contentAlignment = Alignment.Center,
        ) {
            PlaylistGlyph(playlist.iconName, colors.accent, Modifier.size(if (large) 28.dp else 22.dp))
        }
        val titleStyle = ru.e1173.nookast.designsystem.NookType.rowTitle.scaled(if (large) 1.24f else 1f)
        val countStyle = ru.e1173.nookast.designsystem.NookType.bodySmall
        // Every tile is as tall as a two-line title plus the count, so the grid stays even
        // whatever the names are (user, 27.10.2026); shorter content is centred.
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            Column(Modifier.alpha(0f).clearAndSetSemantics {}) {
                Text("", style = titleStyle, minLines = 2)
                Text("", style = countStyle, minLines = 1)
            }
            Column {
                Text(
                    playlist.title(),
                    style = ru.e1173.nookast.designsystem.NookType.rowTitle,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    playlist.countLine() ?: AnnotatedString(playlist.summary()),
                    style = countStyle,
                    color = colors.textSecondary,
                    // A narrow tile wrapped «1000 выпусков» and showed the number alone (BL-042).
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = countStyle.fontSize, stepSize = 0.5.sp),
                )
            }
        }
    }
}

/** A Dashboard list in the shared episode rows (user, 27.10.2026). */
@Composable
private fun DashboardEpisodeSection(
    title: String,
    emptyText: Int,
    entries: List<QueueListEntry>,
    allEntries: List<QueueListEntry>,
    state: QueueUiState,
    currentEpisodeId: Int?,
    isPlaying: Boolean,
    largeControls: Boolean,
    actions: EpisodeListActions,
    action: String? = null,
    onAction: () -> Unit = {},
    actionExpanded: Boolean = false,
    downloadedAll: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DashboardSectionHeader(title, action, onAction, actionExpanded)
        if (entries.isEmpty()) {
            DashboardEmpty(emptyText)
        }
        entries.forEach { entry ->
            val index = allEntries.indexOfFirst { it.episodeId == entry.episodeId }.coerceAtLeast(0)
            val download = state.downloadStates[entry.episodeId]
            val downloaded = downloadedAll || download == EpisodeDownloadState.DOWNLOADED
            DashboardEpisodeCard(
                title = entry.episodeTitle.orEmpty(),
                artworkUrl = entry.artworkUrl.orEmpty(),
                podcastName = entry.podcastName,
                durationSeconds = entry.durationSeconds,
                listenedSeconds = entry.listenDurationSeconds,
                completed = entry.completed == true,
                downloaded = downloaded,
                downloading = download == EpisodeDownloadState.QUEUED || download == EpisodeDownloadState.DOWNLOADING,
                downloadProgress = state.downloadProgress[entry.episodeId],
                largeControls = largeControls,
                labels = LocalEpisodeLabels.current[entry.episodeId].orEmpty(),
                onOpen = { actions.onOpen(allEntries, index) },
                menu = standardEpisodeMenu(
                    downloaded = downloaded,
                    completed = entry.completed == true,
                    onAddToQueue = { actions.onAddToQueue(entry) },
                    onMarkPlayed = { actions.onMarkPlayed(entry) },
                    onMarkUnplayed = null,
                    onDownload = { actions.onDownload(entry) },
                    onDeleteDownload = { actions.onDeleteDownload(entry.episodeId) },
                    onHide = LocalHiddenEpisodes.current.onHide(entry.episodeId),
                    onRestore = LocalHiddenEpisodes.current.onRestore(entry.episodeId),
                ),
            )
        }
    }
}

@Composable
private fun DashboardSectionHeader(
    title: String,
    action: String? = null,
    onAction: () -> Unit = {},
    actionExpanded: Boolean = false,
) {
    val colors = LocalNookastColors.current
    ru.e1173.nookast.designsystem.NookSectionTitle(
        title,
        Modifier.padding(start = 4.dp),
        trailing = if (action == null) null else ({
        // A small round chevron instead of «Показать все» / «Свернуть», which did not fit next to
        // a long title (user, 28.10.2026). The words stay as its accessibility label.
        action?.let { label ->
            val turn by androidx.compose.animation.core.animateFloatAsState(
                if (actionExpanded) 180f else 0f,
                label = "sectionChevron",
            )
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(colors.accent.copy(alpha = 0.14f))
                    .clickable(onClickLabel = label, onClick = onAction)
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.material3.Icon(
                    ru.e1173.nookast.designsystem.NookIcons.ChevronDown,
                    contentDescription = null,
                    tint = colors.accentText,
                    modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = turn },
                )
            }
        }
        }),
    )
}

@Composable
private fun DashboardMessage(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = DashboardTileShape,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Text(
            text,
            modifier = Modifier.padding(12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}

@Composable
private fun DashboardEmpty(resource: Int) {
    // Home's sections: the compact empty state, without the drawing (design audit 5.6).
    ru.e1173.nookast.designsystem.NookEmptyState(stringResource(resource), Modifier.padding(start = 4.dp), compact = true)
}

@Composable
private fun DashboardSettingsGlyph(modifier: Modifier) {
    val color = ru.e1173.nookast.designsystem.LocalNookastColors.current.textPrimary
    // Drawn from NookIcons (design audit 3.7).
    androidx.compose.material3.Icon(ru.e1173.nookast.designsystem.NookIcons.Settings, contentDescription = null, tint = color, modifier = modifier)
}

@Composable
private fun DashboardPlaylist.summary(): String = when {
    description.isNotBlank() -> description
    includePartiallyPlayed && !includeUnplayed && !includePlayed -> stringResource(R.string.dashboard_playlist_partial)
    maxDurationSeconds != null -> stringResource(R.string.dashboard_playlist_max_minutes, maxDurationSeconds / 60)
    timeFilterHours != null -> stringResource(R.string.dashboard_playlist_recent_hours, timeFilterHours)
    else -> stringResource(R.string.dashboard_smart_playlist)
}

private fun DashboardEpisode.toQueueEntry(index: Int) = QueueListEntry(
    episodeId = episodeId,
    queuePosition = index,
    episodeTitle = title,
    podcastName = podcastName,
    artworkUrl = artworkUrl,
    mediaUrl = mediaUrl,
    durationSeconds = durationSeconds,
    listenDurationSeconds = listenedSeconds.toDouble(),
    completed = completed,
    description = "",
    publishedAt = publishedAt,
    downloaded = downloadedOnServer,
    refreshedAtEpochMs = null,
)

private fun LocalDownloadedEpisode.toQueueEntry(index: Int) = QueueListEntry(
    episodeId = episodeId,
    queuePosition = index,
    episodeTitle = title,
    podcastName = podcastName,
    artworkUrl = artworkUrl,
    mediaUrl = "",
    durationSeconds = durationSeconds,
    listenDurationSeconds = listenedSeconds,
    completed = completed,
    description = "",
    publishedAt = publishedAt,
    downloaded = true,
    refreshedAtEpochMs = completedAtEpochMs,
)

@Composable
private fun remaining(duration: Int, listened: Int): String {
    val minutes = (duration - listened).coerceAtLeast(0) / 60
    return if (minutes > 0) {
        minutesLeftLabel(minutes)
    } else {
        stringResource(R.string.podcast_played)
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> String.format(Locale.getDefault(), "%.0f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.getDefault(), "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
