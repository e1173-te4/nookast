package ru.e1173.nookast.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.e1173.nookast.R
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.remote.QueueLoadError
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookButton
import ru.e1173.nookast.designsystem.NookButtonVariant
import ru.e1173.nookast.designsystem.NookEmptyState
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookPullToRefresh
import ru.e1173.nookast.designsystem.NookSwipeAction
import ru.e1173.nookast.designsystem.NookSwipeTone
import ru.e1173.nookast.designsystem.NookTextSegments
import ru.e1173.nookast.designsystem.NookTextSegmentsSize
import ru.e1173.nookast.designsystem.ScaledAlertDialog
import ru.e1173.nookast.offline.EpisodeDownloadState
import ru.e1173.nookast.preferences.AppPreferencesViewModel

/** The «All» list as the caller has it: the newest episodes and their last read. */
internal class FeedList(
    val entries: List<QueueListEntry>,
    /** How many of [entries] are in sight without the hidden ones. */
    val shown: Int,
    val refreshing: Boolean,
    val error: QueueLoadError?,
    val onRefresh: () -> Unit,
)

/** What both lists of the Feed need to draw their rows. */
internal class FeedRows(
    val currentEpisodeId: Int?,
    val isPlaying: Boolean,
    val downloadStates: Map<Int, EpisodeDownloadState>,
    val downloadProgress: Map<Int, Float?>,
    val wide: Boolean,
    val largeControls: Boolean,
    val actions: EpisodeListActions,
)

/** What the inbox can do; the swipes and the menus run the same. */
internal class InboxActions(
    val onQueue: (QueueListEntry) -> Unit,
    val onDismiss: (List<Int>) -> Unit,
    val onShowAll: (Boolean) -> Unit,
)

/**
 * The Feed tab. On PinePods 0.9.3 it opens on the inbox and has «Inbox | All» (BL-070, DEC-090); an
 * older or not yet known server has the list of the newest episodes alone, as before.
 */
@Composable
internal fun FeedRoute(all: FeedList, rows: FeedRows) {
    val inboxModel: InboxViewModel = viewModel()
    val queueModel: QueueViewModel = viewModel()
    val preferences: AppPreferencesViewModel = viewModel()
    val inbox by inboxModel.state.collectAsStateWithLifecycle()
    val display by preferences.state.collectAsStateWithLifecycle()
    val showInbox = inbox.available && !display.feedShowsAll
    val refresh = {
        // Asked in either case until the server is known to have an inbox.
        if (!inbox.available || showInbox) inboxModel.refresh()
        if (!showInbox) all.onRefresh()
    }
    // Again when the internet returns. Without it too: the server may be at home.
    val offline = LocalOffline.current
    LaunchedEffect(offline, inbox.known, showInbox) { if (inbox.known) refresh() }
    // A request begun offline may still hang at that moment and fail only later.
    RefreshWhenOnlineAgain(failed = (if (showInbox) inbox.error else all.error) != null, refresh)
    // Back in the app after a while: the list promises that new episodes come by themselves.
    LifecycleStartEffect(showInbox) {
        if (showInbox) inboxModel.refreshIfOld()
        onStopOrDispose {}
    }
    // Pull to refresh with the screen's own refresh (design audit 4.8).
    NookPullToRefresh(refreshing = if (showInbox) inbox.refreshing else all.refreshing, onRefresh = refresh, topInset = LocalTopInset.current) {
        FeedScreen(
            all = all,
            inbox = inbox,
            showInbox = showInbox,
            rows = rows,
            onRetry = refresh,
            inboxActions = remember(inboxModel, queueModel, preferences) {
                InboxActions(queueModel::addEpisodeToQueueUndoable, inboxModel::dismiss, preferences::setFeedShowsAll)
            },
        )
    }
}

@Composable
internal fun FeedScreen(
    all: FeedList,
    inbox: InboxUiState,
    showInbox: Boolean,
    rows: FeedRows,
    onRetry: () -> Unit,
    inboxActions: InboxActions,
) {
    val colors = LocalNookastColors.current
    var confirmDismissAll by remember { mutableStateOf(false) }
    val entries = if (showInbox) inbox.entries else all.entries
    val header: (@Composable () -> Unit)? = if (!inbox.available) {
        null
    } else {
        {
            NookTextSegments(
                stringResource(R.string.feed_inbox) to stringResource(R.string.feed_all),
                selectedIndex = if (showInbox) 0 else 1,
                onSelect = { inboxActions.onShowAll(it == 1) },
                size = if (rows.largeControls) NookTextSegmentsSize.CAR else if (rows.wide) NookTextSegmentsSize.WIDE else NookTextSegmentsSize.PHONE,
            )
        }
    }
    val options = if (showInbox) {
        val dismiss = stringResource(R.string.inbox_dismiss)
        val dismissShort = stringResource(R.string.inbox_dismiss_short)
        val queueShort = stringResource(R.string.inbox_queue_short)
        EpisodeListOptions(
            listKey = INBOX_LIST,
            loaded = inbox.loaded,
            header = header,
            empty = if (inbox.loaded) {
                {
                    NookEmptyState(
                        title = stringResource(R.string.inbox_empty_title),
                        message = stringResource(R.string.inbox_empty_message),
                        actionLabel = stringResource(R.string.inbox_show_all),
                        onAction = { inboxActions.onShowAll(true) },
                    )
                }
            } else {
                null
            },
            listMenu = listOf(EpisodeMenuItem(stringResource(R.string.inbox_dismiss_all), NookIcons.ListChecks, onClick = { confirmDismissAll = true })),
            episodeMenu = { entry -> listOf(EpisodeMenuItem(dismiss, NookIcons.ListChecks, onClick = { inboxActions.onDismiss(listOf(entry.episodeId)) })) },
            swipe = { entry ->
                NookSwipeAction(
                    queueShort,
                    NookSwipeTone.ACCENT,
                    { modifier, color -> Icon(NookIcons.ListPlus, null, modifier, tint = color) },
                    immediate = true,
                    leaves = true,
                    onAction = { inboxActions.onQueue(entry) },
                ) to NookSwipeAction(
                    dismissShort,
                    NookSwipeTone.NEUTRAL,
                    { modifier, color -> Icon(NookIcons.Check, null, modifier, tint = color) },
                    immediate = true,
                    leaves = true,
                    onAction = { inboxActions.onDismiss(listOf(entry.episodeId)) },
                )
            },
        )
    } else {
        EpisodeListOptions(header = header, hidePlayedInMenu = inbox.available)
    }
    EpisodeListScreen(
        title = stringResource(R.string.feed_title),
        subtitle = when {
            // One line next to the switch, or the header jumps with every tap on it.
            !showInbox -> if (inbox.available) pluralStringResource(R.plurals.dashboard_episode_count, all.shown, all.shown) else stringResource(R.string.feed_subtitle, all.shown)
            inbox.entries.isNotEmpty() -> pluralStringResource(R.plurals.inbox_subtitle, inbox.entries.size, inbox.entries.size)
            inbox.loaded -> stringResource(R.string.inbox_subtitle_empty)
            else -> ""
        },
        description = null,
        glyph = { FeedGlyph(Modifier.size(44.dp), colors.onAccent) },
        entries = entries,
        loading = if (showInbox) inbox.refreshing || (!inbox.loaded && inbox.error == null) else all.refreshing,
        // Read once, the inbox stays as it was, empty included: an error would hide «all done».
        error = if (showInbox) inbox.error.takeUnless { inbox.loaded } else all.error,
        currentEpisodeId = rows.currentEpisodeId,
        isPlaying = rows.isPlaying,
        downloadStates = rows.downloadStates,
        downloadProgress = rows.downloadProgress,
        wide = rows.wide,
        largeControls = rows.largeControls,
        actions = rows.actions,
        onRetry = onRetry,
        playlistId = FEED_HIDE_PLAYED_KEY.takeUnless { showInbox },
        options = options,
    )
    if (confirmDismissAll) {
        // The episodes on the screen when the question was asked: one that comes meanwhile is new.
        val asked = remember { inbox.entries.map { it.episodeId } }
        ScaledAlertDialog(
            onDismissRequest = { confirmDismissAll = false },
            title = { Text(stringResource(R.string.inbox_dismiss_all_question)) },
            text = { Text(stringResource(R.string.inbox_dismiss_all_message)) },
            dismissButton = {
                NookButton(stringResource(R.string.sync_cancel), { confirmDismissAll = false }, variant = NookButtonVariant.Text)
            },
            confirmButton = {
                NookButton(
                    text = stringResource(R.string.inbox_dismiss_all),
                    onClick = {
                        confirmDismissAll = false
                        inboxActions.onDismiss(asked)
                    },
                    variant = NookButtonVariant.Text,
                )
            },
        )
    }
}

private const val INBOX_LIST = "inbox"
