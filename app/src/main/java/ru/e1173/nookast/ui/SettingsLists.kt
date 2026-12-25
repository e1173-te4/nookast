package ru.e1173.nookast.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.e1173.nookast.R
import ru.e1173.nookast.data.remote.DashboardPlaylist
import ru.e1173.nookast.data.remote.MAX_FEED_EPISODE_COUNT
import ru.e1173.nookast.data.remote.MIN_FEED_EPISODE_COUNT
import ru.e1173.nookast.designsystem.NookChoice
import ru.e1173.nookast.designsystem.NookChoiceRow
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookNavRow
import ru.e1173.nookast.designsystem.NookSettingsGroup
import ru.e1173.nookast.designsystem.NookStepperRow
import ru.e1173.nookast.designsystem.NookSwitchRow
import ru.e1173.nookast.player.QueueInsertionPosition
import ru.e1173.nookast.player.QueueSwipeAction
import ru.e1173.nookast.preferences.AppPreferencesViewModel

/** What the listener changes in [ListsSettingsContent]. */
internal class ListsSettingsActions(
    val onManualPosition: (QueueInsertionPosition) -> Unit = {},
    /** Null: an episode started from another list stays out of the queue. */
    val onStartedPosition: (QueueInsertionPosition?) -> Unit = {},
    val onSwipeStart: (QueueSwipeAction) -> Unit = {},
    val onSwipeEnd: (QueueSwipeAction) -> Unit = {},
    val onFeedCount: (Int) -> Unit = {},
    val onPlaylists: () -> Unit = {},
    val onLabel: () -> Unit = {},
)

/** Settings → Lists and gestures (DEC-105): Up Next, its swipes, the Feed and Home, the server's label. */
@Composable
internal fun ListsSettings(
    playlists: List<DashboardPlaylist>,
    onManualPosition: (QueueInsertionPosition) -> Unit,
    onStartedPosition: (QueueInsertionPosition) -> Unit,
    onSwipeStart: (QueueSwipeAction) -> Unit,
    onSwipeEnd: (QueueSwipeAction) -> Unit,
    onOpen: (SettingsSubpage) -> Unit,
) {
    val player: PlayerSettingsViewModel = viewModel()
    val settings by player.settings.collectAsStateWithLifecycle()
    // The web app may have changed the place for «Add to queue».
    LaunchedEffect(player) { player.refreshManualQueuePosition() }
    val display: AppPreferencesViewModel = viewModel()
    val shown by display.state.collectAsStateWithLifecycle()
    val labels: HiddenLabelViewModel = viewModel()
    val label by labels.label.collectAsStateWithLifecycle()
    ListsSettingsContent(
        settings = settings,
        feedCount = shown.feedEpisodeCount,
        shownPlaylists = if (playlists.isEmpty()) null else playlists.count { it.playlistId !in shown.hiddenDashboardPlaylists },
        label = label?.name,
        actions = ListsSettingsActions(
            onManualPosition = onManualPosition,
            onStartedPosition = { position ->
                position?.let(onStartedPosition)
                player.setAutoAddStartedEpisodeToQueue(position != null)
            },
            onSwipeStart = onSwipeStart,
            onSwipeEnd = onSwipeEnd,
            onFeedCount = display::setFeedEpisodeCount,
            onPlaylists = { onOpen(SettingsSubpage.PLAYLISTS) },
            onLabel = { onOpen(SettingsSubpage.LABEL) },
        ),
    )
}

@Composable
internal fun ListsSettingsContent(settings: PlayerSettings, feedCount: Int, shownPlaylists: Int?, label: String?, actions: ListsSettingsActions) {
    val afterCurrent = NookChoice(QueueInsertionPosition.AFTER_CURRENT, stringResource(R.string.settings_queue_after_current))
    val first = NookChoice(QueueInsertionPosition.FIRST, stringResource(R.string.settings_queue_first))
    val last = NookChoice(QueueInsertionPosition.LAST, stringResource(R.string.settings_queue_last))
    NookSettingsGroup(label = stringResource(R.string.settings_queue_insertion)) {
        NookChoiceRow(
            title = stringResource(R.string.settings_queue_manual_title),
            // The server has no «first» (BL-006).
            choices = if (settings.manualQueuePositionOnServer) listOf(afterCurrent, last) else listOf(afterCurrent, first, last),
            selected = settings.manualQueuePosition,
            onChoose = actions.onManualPosition,
        )
        NookChoiceRow(
            title = stringResource(R.string.settings_queue_on_playback_title),
            choices = listOf<NookChoice<QueueInsertionPosition?>>(
                NookChoice(first.value, first.label),
                NookChoice(last.value, last.label),
                NookChoice(null, stringResource(R.string.settings_queue_dont_add)),
            ),
            selected = settings.playbackStartQueuePosition.takeIf { settings.autoAddStartedEpisodeToQueue },
            onChoose = actions.onStartedPosition,
        )
    }
    NookSettingsGroup(label = stringResource(R.string.settings_queue_swipe_actions)) {
        SwipeRow(stringResource(R.string.settings_queue_swipe_start_title), settings.queueSwipeStartAction, actions.onSwipeStart)
        SwipeRow(stringResource(R.string.settings_queue_swipe_end_title), settings.queueSwipeEndAction, actions.onSwipeEnd)
    }
    NookSettingsGroup(label = stringResource(R.string.settings_feed_and_home)) {
        val title = stringResource(R.string.feed_count_title)
        NookStepperRow(
            title = title,
            value = feedCount.toString(),
            onStep = { up, held -> actions.onFeedCount(nextFeedCount(feedCount, up, held)) },
            canDecrease = feedCount > MIN_FEED_EPISODE_COUNT,
            canIncrease = feedCount < MAX_FEED_EPISODE_COUNT,
            decreaseDescription = stringResource(R.string.skip_less, title),
            increaseDescription = stringResource(R.string.skip_more, title),
        )
        if (shownPlaylists != null) {
            NookNavRow(stringResource(R.string.settings_dashboard_playlists), actions.onPlaylists, value = shownPlaylists.toString())
        }
    }
    // No server that keeps labels: nothing to name.
    if (label != null) {
        NookSettingsGroup(label = stringResource(R.string.hidden_label_group), footer = stringResource(R.string.hidden_label_help)) {
            NookNavRow(stringResource(R.string.hidden_label_title), actions.onLabel, value = label)
        }
    }
}

@Composable
private fun SwipeRow(title: String, selected: QueueSwipeAction, onChoose: (QueueSwipeAction) -> Unit) {
    // An older server has no labels, so hiding is offered only where it works.
    val hiding = LocalHiddenEpisodes.current.available || selected == QueueSwipeAction.HIDE_EPISODE
    val choices = listOfNotNull(
        NookChoice(QueueSwipeAction.DOWNLOAD_OR_DELETE, stringResource(R.string.settings_queue_swipe_download), NookIcons.DownloadLine),
        NookChoice(QueueSwipeAction.MARK_PLAYED, stringResource(R.string.settings_queue_swipe_mark_played), NookIcons.CheckLine),
        if (hiding) NookChoice(QueueSwipeAction.HIDE_EPISODE, stringResource(R.string.episode_hide), NookIcons.Shelf) else null,
        NookChoice(QueueSwipeAction.REMOVE_FROM_QUEUE, stringResource(R.string.settings_queue_swipe_remove), NookIcons.QueueRemove),
        NookChoice(QueueSwipeAction.NONE, stringResource(R.string.settings_queue_swipe_none), NookIcons.Ban, dividerBefore = true),
    )
    NookChoiceRow(title, choices, selected, onChoose)
}

/** One by one with a tap, by fives with a held button. */
internal fun nextFeedCount(count: Int, up: Boolean, held: Boolean): Int {
    val next = when {
        !held -> if (up) count + 1 else count - 1
        up -> (count / HELD_STEP + 1) * HELD_STEP
        else -> (count - 1) / HELD_STEP * HELD_STEP
    }
    return next.coerceIn(MIN_FEED_EPISODE_COUNT, MAX_FEED_EPISODE_COUNT)
}

private const val HELD_STEP = 5

/** Which smart playlists Home shows; a choice of this device, not of the server. */
@Composable
internal fun HomePlaylistsSettings(playlists: List<DashboardPlaylist>) {
    val preferences: AppPreferencesViewModel = viewModel()
    val display by preferences.state.collectAsStateWithLifecycle()
    NookSettingsGroup {
        playlists.forEach { playlist ->
            NookSwitchRow(
                title = playlist.name,
                checked = playlist.playlistId !in display.hiddenDashboardPlaylists,
                onCheckedChange = { preferences.setDashboardPlaylistHidden(playlist.playlistId, !it) },
            )
        }
    }
}
