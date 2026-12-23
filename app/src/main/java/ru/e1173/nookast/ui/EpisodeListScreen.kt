package ru.e1173.nookast.ui

import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import ru.e1173.nookast.designsystem.leavingTitle
import ru.e1173.nookast.designsystem.trackLargeTitle
import ru.e1173.nookast.designsystem.trackHeaderBar
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.NookSwipeAction
import ru.e1173.nookast.designsystem.NookSwipeRow
import ru.e1173.nookast.designsystem.nookCard
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import ru.e1173.nookast.preferences.PodcastViewMode
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import ru.e1173.nookast.R
import ru.e1173.nookast.offline.EpisodeDownloadState
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.remote.PlaylistRules
import ru.e1173.nookast.data.remote.QueueLoadError
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookExpandable
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookType

/** What one list adds to [EpisodeListScreen]; the defaults are the playlists and the plain Feed. */
internal class EpisodeListOptions(
    /** Another list in the same screen: it opens at its top and is «loaded once» on its own. */
    val listKey: Any = Unit,
    /** Whether the list was ever read, where the caller knows; null = seen here, by its loading ending. */
    val loaded: Boolean? = null,
    /** Under the title, on an empty list too. */
    val header: (@Composable () -> Unit)? = null,
    /** In place of the usual line about an empty list. */
    val empty: (@Composable () -> Unit)? = null,
    /** «Hide played» in the «⋯» of the list instead of its own button. */
    val hidePlayedInMenu: Boolean = false,
    val listMenu: List<EpisodeMenuItem> = emptyList(),
    /** After the standard items of an episode. */
    val episodeMenu: (QueueListEntry) -> List<EpisodeMenuItem> = { emptyList() },
    /** What a row does on a swipe to the right and to the left. */
    val swipe: (QueueListEntry) -> Pair<NookSwipeAction?, NookSwipeAction?> = { null to null },
)

/** What the rows of an [EpisodeListScreen] can do; the same handlers as a podcast page. */
internal class EpisodeListActions(
    val onOpen: (List<QueueListEntry>, Int) -> Unit,
    val onPlay: (List<QueueListEntry>, Int) -> Unit,
    val onTogglePlayback: () -> Unit,
    val onAddToQueue: (QueueListEntry) -> Unit,
    val onMarkPlayed: (QueueListEntry) -> Unit,
    val onDownload: (QueueListEntry) -> Unit,
    val onDeleteDownload: (Int) -> Unit,
)

/**
 * A list of episodes in the layout of a podcast page (user, 27.10.2026): the Feed and smart
 * playlists. The header carries the list's name instead of a podcast's, no settings gear; the
 * description card states the list's rules when it has them. Rows are the shared [EpisodeRow].
 */
@Composable
internal fun EpisodeListScreen(
    title: String,
    subtitle: String,
    description: String?,
    glyph: @Composable () -> Unit,
    entries: List<QueueListEntry>,
    loading: Boolean,
    error: QueueLoadError?,
    currentEpisodeId: Int?,
    isPlaying: Boolean,
    downloadStates: Map<Int, EpisodeDownloadState>,
    downloadProgress: Map<Int, Float?>,
    wide: Boolean,
    largeControls: Boolean,
    actions: EpisodeListActions,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    /** The Feed'''s «Try again» after a failed load (design audit 5.6). */
    onRetry: (() -> Unit)? = null,
    /** Covers in the rows: smart playlists show them, the Feed does not (user, 29.10.2026). */
    showArtwork: Boolean = false,
    /** A smart playlist or the Feed ([FEED_HIDE_PLAYED_KEY]) can hide its played episodes like a
     *  podcast page (user, 29.10.2026). */
    playlistId: Int? = null,
    /** What the «Inbox» half of the Feed adds and changes (BL-070). */
    options: EpisodeListOptions = EpisodeListOptions(),
) {
    val colors = LocalNookastColors.current
    val preferences: ru.e1173.nookast.preferences.AppPreferencesViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val display by preferences.state.collectAsStateWithLifecycle()
    val tiles = display.episodeListViewMode == PodcastViewMode.GRID
    val hidePlayed = playlistId != null && playlistId in display.hidePlayedPlaylistIds
    val hiding = LocalHiddenEpisodes.current
    var showHidden by rememberShowHidden(playlistId)
    val hasHidden = remember(entries, hiding) { entries.any { it.episodeId in hiding.ids } }
    val shown = remember(entries, hidePlayed, hiding, showHidden) {
        entries.filter { !(hidePlayed && it.completed == true) && (showHidden || it.episodeId !in hiding.ids) }
    }
    // Dimmed episodes are for looking and returning: Play passes them by.
    val playable = remember(shown, hiding) { shown.playable(hiding.ids) { it.episodeId } }
    val play: (QueueListEntry) -> Unit = { entry ->
        val list = shown.playable(hiding.ids, picked = entry.episodeId) { it.episodeId }
        actions.onPlay(list, list.indexOf(entry))
    }
    val scale = if (largeControls) 4f / 3f else 1f
    val gridState = androidx.compose.runtime.key(options.listKey) { rememberLazyGridState() }
    ScrollToTopEffect { gridState.animateScrollToItem(0) }
    val scrolled by remember(gridState) {
        derivedStateOf { gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0 }
    }
    // Skeletons only before the list has loaded once: a visit refreshes it quietly (review of audit 5).
    var listLoadedOnce by androidx.compose.runtime.saveable.rememberSaveable(options.listKey) { mutableStateOf(false) }
    var listWasLoading by remember(options.listKey) { mutableStateOf(false) }
    LaunchedEffect(options.listKey, loading, entries.isNotEmpty()) {
        if (entries.isNotEmpty() || (listWasLoading && !loading)) listLoadedOnce = true
        listWasLoading = loading
    }
    val loadedOnce = options.loaded ?: listLoadedOnce
    val density = androidx.compose.ui.platform.LocalDensity.current
    // A playlist opened from the Dashboard owns the whole width for its glass bar; the Feed is
    // inset by the app.
    val sides = if (onBack != null) 7.dp else 0.dp
    val playInBar = with(density) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp() } >= PLAY_IN_BAR * density.fontScale * scale
    val playAll: @Composable () -> Unit = {
        ru.e1173.nookast.designsystem.NookButton(
            stringResource(R.string.list_play_all),
            // Play takes what the list shows: a hidden episode must not start (BL-069, BL-071).
            onClick = { actions.onPlay(playable, 0) },
            enabled = playable.isNotEmpty(),
            icon = NookIcons.Play,
            scale = scale,
        )
    }
    // Ends its row: what the list leaves out, its view, and the rest behind «⋯».
    val controls: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        if (entries.isEmpty()) {
            Spacer(Modifier.weight(1f))
        } else {
            Box(Modifier.weight(1f).padding(end = if (hasHidden) 0.dp else 8.dp), contentAlignment = Alignment.CenterEnd) {
                if (playlistId != null && !options.hidePlayedInMenu) {
                    HidePlayedToggle(hidePlayed) { preferences.setPlaylistHidePlayed(playlistId, !hidePlayed) }
                }
            }
            PodcastViewToggle(display.episodeListViewMode, preferences::setEpisodeListViewMode)
            ListMoreMenu(
                hasHidden,
                showHidden,
                scale = 1f,
                width = 36.dp,
                more = buildList {
                    if (playlistId != null && options.hidePlayedInMenu) {
                        add(
                            EpisodeMenuItem(
                                stringResource(if (hidePlayed) R.string.episodes_show_played else R.string.podcast_hide_played),
                                onClick = { preferences.setPlaylistHidePlayed(playlistId, !hidePlayed) },
                            ),
                        )
                    }
                    addAll(options.listMenu)
                },
                onShowHidden = { showHidden = it },
            )
        }
    }
    val grid: @Composable (Dp) -> Unit = { topPadding ->
    LazyVerticalGrid(
        flingBehavior = deviceFling(),
        columns = if (tiles) GridCells.Adaptive(168.dp * scale) else GridCells.Fixed(1),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = sides, end = sides, top = topPadding, bottom = 16.dp + LocalBottomInset.current),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(if (tiles) 8.dp else ru.e1173.nookast.designsystem.ROW_SPACING),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (onBack == null) {
                    FeedHead(
                        title = title,
                        count = { ListCount(subtitle, loading, scale) },
                        glyph = glyph,
                        switch = options.header,
                        play = playAll,
                        controls = controls,
                        scale = scale,
                    )
                }
                if (!description.isNullOrBlank()) {
                    val shape = ru.e1173.nookast.designsystem.NookShapes.l
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .nookCard(radius = ru.e1173.nookast.designsystem.NookShapes.lRadius)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        NookExpandable(
                            collapsedHeight = 66.dp,
                            moreLabel = stringResource(R.string.description_more),
                            lessLabel = stringResource(R.string.description_less),
                        ) {
                            Text(
                                description,
                                style = ru.e1173.nookast.designsystem.NookType.body,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
                if (error != null && entries.isEmpty()) {
                    ru.e1173.nookast.designsystem.NookEmptyState(
                        title = stringResource(R.string.empty_feed_error_title),
                        message = stringResource(R.string.feed_error),
                        actionLabel = stringResource(R.string.empty_retry),
                        onAction = onRetry,
                    )
                } else if (entries.isEmpty() && options.empty != null) {
                    options.empty.invoke()
                } else if (entries.isEmpty() && (loadedOnce || (options.loaded == null && !loading))) {
                    ru.e1173.nookast.designsystem.NookEmptyState(
                        title = stringResource(R.string.empty_feed_title),
                        message = stringResource(R.string.empty_feed_message),
                    )
                } else if (entries.isEmpty() && !loadedOnce) {
                    // First load: placeholders of the rows (design audit 5.4).
                    ru.e1173.nookast.designsystem.NookSkeletonRows(6, artwork = showArtwork)
                }
                if (entries.isNotEmpty()) {
                    if (onBack != null && !playInBar) playAll()
                    if (onBack != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { controls() }
                    if (shown.isEmpty()) {
                        Text(
                            stringResource(R.string.podcast_no_visible_episodes),
                            style = ru.e1173.nookast.designsystem.NookType.body,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }
        itemsIndexed(shown, key = { _, entry -> entry.episodeId }) { index, entry ->
            val state = downloadStates[entry.episodeId]
            val downloaded = state == EpisodeDownloadState.DOWNLOADED
            val current = entry.episodeId == currentEpisodeId
            val date = episodeDateLabel(entry.publishedAt)
            val podcast = entry.podcastName?.takeIf { !showArtwork && it.isNotBlank() }
            val menu = standardEpisodeMenu(
                downloaded = downloaded,
                completed = entry.completed == true,
                onAddToQueue = { actions.onAddToQueue(entry) },
                onMarkPlayed = { actions.onMarkPlayed(entry) },
                onMarkUnplayed = null,
                onDownload = { actions.onDownload(entry) },
                onDeleteDownload = { actions.onDeleteDownload(entry.episodeId) },
                onHide = hiding.onHide(entry.episodeId),
                onRestore = hiding.onRestore(entry.episodeId),
            ).partition { it.destructive }.let { (deleting, usual) -> usual + options.episodeMenu(entry) + deleting }
            if (tiles) {
                EpisodeTile(
                    title = entry.episodeTitle.orEmpty(),
                    subtitle = listOfNotNull(podcast, date).joinToString(META_SEPARATOR),
                    artworkUrl = entry.artworkUrl.orEmpty(),
                    podcastName = entry.podcastName,
                    durationSeconds = entry.durationSeconds,
                    listenedSeconds = entry.listenDurationSeconds,
                    completed = entry.completed == true,
                    downloaded = downloaded,
                    downloading = state == EpisodeDownloadState.QUEUED || state == EpisodeDownloadState.DOWNLOADING,
                    downloadProgress = downloadProgress[entry.episodeId],
                    playing = current && isPlaying,
                    current = current,
                    hidden = entry.episodeId in hiding.ids,
                    labels = LocalEpisodeLabels.current[entry.episodeId].orEmpty(),
                    largeControls = largeControls,
                    onOpen = { actions.onOpen(shown, index) },
                    onPlay = { if (current) actions.onTogglePlayback() else play(entry) },
                    menu = menu,
                )
            } else {
                val row: @Composable () -> Unit = {
                    EpisodeRow(
                title = entry.episodeTitle.orEmpty(),
                date = date,
                name = podcast,
                showArtwork = showArtwork,
                artworkUrl = entry.artworkUrl.orEmpty(),
                podcastName = entry.podcastName,
                durationSeconds = entry.durationSeconds,
                listenedSeconds = entry.listenDurationSeconds,
                completed = entry.completed == true,
                downloaded = downloaded,
                downloading = state == EpisodeDownloadState.QUEUED || state == EpisodeDownloadState.DOWNLOADING,
                downloadProgress = downloadProgress[entry.episodeId],
                playing = current && isPlaying,
                current = current,
                hidden = entry.episodeId in hiding.ids,
                labels = LocalEpisodeLabels.current[entry.episodeId].orEmpty(),
                largeControls = largeControls,
                onOpen = { actions.onOpen(shown, index) },
                onPlay = { if (current) actions.onTogglePlayback() else play(entry) },
                menu = menu,
                    )
                }
                val (swipeStart, swipeEnd) = options.swipe(entry)
                if (swipeStart == null && swipeEnd == null) {
                    row()
                } else {
                    NookSwipeRow(
                        entry.episodeId,
                        swipeStart,
                        swipeEnd,
                        RoundedCornerShape(ru.e1173.nookast.designsystem.NookShapes.lRadius * scale),
                        Modifier.animateItem(),
                    ) { row() }
                }
            }
        }
    }
    }
    if (onBack != null) {
        // Back stays on top as glass over the scrolled list and the status bar (user, 29.10.2026).
        val headerHeight = with(density) { (NookType.heroTitle.lineHeight * scale).toDp() + (NookType.meta.lineHeight * scale).toDp() } + 12.dp
        GlassHeaderScreen(
            headerHeight = maxOf(64.dp * scale, headerHeight),
            scrolled = scrolled,
            modifier = modifier.fillMaxSize(),
            header = { PlaylistBar(title, { ListCount(subtitle, loading, scale) }, playAll.takeIf { playInBar }, onBack, scale) },
        ) { topPadding -> grid(topPadding + 4.dp) }
    } else {
        Box(modifier.fillMaxSize()) { grid(LocalTopInset.current + 4.dp) }
    }
}

/**
 * The rules of a smart playlist in words (user: show how the list is built), e.g. «15–45 мин ·
 * новые и начатые · сначала новые».
 */
@Composable
internal fun playlistRulesText(rules: PlaylistRules): String {
    val parts = mutableListOf<String>()
    val min = rules.minDurationMinutes
    val max = rules.maxDurationMinutes
    when {
        min != null && max != null -> parts += stringResource(R.string.rule_duration_between, min, max)
        min != null -> parts += stringResource(R.string.rule_duration_over, min)
        max != null -> parts += stringResource(R.string.rule_duration_under, max)
    }
    val states = buildList {
        if (rules.includeUnplayed) add(stringResource(R.string.rule_state_new))
        if (rules.includePartiallyPlayed) add(stringResource(R.string.rule_state_started))
        if (rules.includePlayed) add(stringResource(R.string.rule_state_played))
    }
    if (states.size in 1..2) parts += states.joinToString(stringResource(R.string.rule_and))
    if (states.size == 3) parts += stringResource(R.string.rule_state_all)
    rules.timeFilterHours?.let { hours ->
        parts += if (hours % 24 == 0) {
            pluralStringResource(R.plurals.rule_last_days, hours / 24, hours / 24)
        } else {
            pluralStringResource(R.plurals.rule_last_hours, hours, hours)
        }
    }
    if (rules.podcastCount > 0) parts += pluralStringResource(R.plurals.rule_podcasts, rules.podcastCount, rules.podcastCount)
    when (rules.sortOrder) {
        "date_desc" -> parts += stringResource(R.string.rule_sort_newest)
        "date_asc" -> parts += stringResource(R.string.rule_sort_oldest)
        "duration_asc" -> parts += stringResource(R.string.rule_sort_shortest)
        "duration_desc" -> parts += stringResource(R.string.rule_sort_longest)
    }
    return parts.joinToString(META_SEPARATOR)
}

/**
 * «Hide played» of the podcast pages, shared with smart playlists (user, 29.10.2026): a small
 * check box and its label, no highlight on tap.
 */
@Composable
internal fun HidePlayedToggle(hidePlayed: Boolean, modifier: Modifier = Modifier, onToggle: () -> Unit) {
    Row(
        modifier = modifier
            // 48 dp to touch, though the box and label are smaller (independent review of audit 1–2).
            .heightIn(min = 48.dp)
            .clip(ru.e1173.nookast.designsystem.NookShapes.xs)
            // One label; the box alone shows the state, and TalkBack hears a check box (design audit 1.3).
            .toggleable(
                value = hidePlayed,
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                role = androidx.compose.ui.semantics.Role.Checkbox,
                onValueChange = { onToggle() },
            )
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CompactCheckbox(checked = hidePlayed)
        Text(
            stringResource(R.string.podcast_hide_played),
            style = ru.e1173.nookast.designsystem.NookType.meta,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}

/** Key of the Feed among the lists that hide their played episodes (user, 29.10.2026). */
internal const val FEED_HIDE_PLAYED_KEY = Int.MAX_VALUE
