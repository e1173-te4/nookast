package ru.e1173.nookast.ui

import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookMenu
import ru.e1173.nookast.designsystem.NookMenuItem
import ru.e1173.nookast.designsystem.NookRowText
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookSwipeRow
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.currentRowCard
import ru.e1173.nookast.designsystem.focusRing
import ru.e1173.nookast.designsystem.liftedRow
import ru.e1173.nookast.designsystem.listenedShare
import ru.e1173.nookast.designsystem.listenedStrip
import ru.e1173.nookast.designsystem.rememberNookRowMetrics
import ru.e1173.nookast.offline.EpisodeDownloadState
import ru.e1173.nookast.player.QueueSwipeAction

/**
 * A row of Up Next (redesign 1.2.10, DEC-098): the shared list row with the time it begins at over the grip.
 * The episode in the player is taller, stands on the lit card and has only the grip: it plays already.
 */
@Composable
internal fun UpNextRow(
    entry: QueueListEntry,
    isCurrent: Boolean,
    isNext: Boolean,
    isPlaying: Boolean,
    /** The clock time this episode begins at, null when it is not known. */
    startsAt: String?,
    downloadState: EpisodeDownloadState,
    downloadProgress: Float?,
    largeControls: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onPlay: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    onDownload: () -> Unit,
    onDeleteDownload: () -> Unit,
    onMarkPlayed: () -> Unit,
    swipeStartAction: QueueSwipeAction,
    swipeEndAction: QueueSwipeAction,
    dragging: Boolean,
    /** How far the row is off the list: 0 in it, 1 in the hand. */
    lift: () -> Float,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    /** With the speed of the finger, in pixels a second. */
    onDragEnd: (Float) -> Unit,
    onDragCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val metrics = rememberNookRowMetrics(largeControls)
    val scale = metrics.scale
    val shape = NookShapes.scaled(NookShapes.lRadius, scale)
    val cover = (if (isCurrent) 68.dp else 48.dp) * scale
    val onHide = LocalHiddenEpisodes.current.onHide(entry.episodeId)
    // «Next» left the row for the time; TalkBack still hears which one it is.
    val spokenTime = startsAt?.let { stringResource(R.string.queue_starts_at, it) }
    val spoken = when {
        isCurrent -> stringResource(R.string.current_episode)
        isNext -> listOfNotNull(stringResource(R.string.queue_next_marker), spokenTime).joinToString()
        else -> spokenTime
    }

    @Composable
    fun swipe(action: QueueSwipeAction) = if (action == QueueSwipeAction.HIDE_EPISODE && onHide == null) {
        null
    } else {
        queueSwipeAction(action, downloadState) {
            when (action) {
                QueueSwipeAction.NONE -> Unit
                QueueSwipeAction.DOWNLOAD_OR_DELETE -> if (downloadState == EpisodeDownloadState.DOWNLOADED) onDeleteDownload() else onDownload()
                QueueSwipeAction.MARK_PLAYED -> onMarkPlayed()
                QueueSwipeAction.REMOVE_FROM_QUEUE -> onRemove()
                QueueSwipeAction.HIDE_EPISODE -> onHide?.invoke()
            }
        }
    }
    NookSwipeRow(entry.episodeId, swipe(swipeStartAction), swipe(swipeEndAction), shape, modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(if (isCurrent) metrics.height + CURRENT_EXTRA * scale else metrics.height)
                .liftedRow(lift, metrics)
                .then(if (isCurrent) Modifier.currentRowCard(metrics, isPlaying, metrics.contentStart + cover / 2) else Modifier.clip(shape))
                .listenedStrip({ listenedShare(entry.durationSeconds, entry.listenDurationSeconds, entry.completed == true && !isCurrent) }, metrics, isCurrent)
                .focusRing(shape)
                .clickable(role = Role.Button, onClick = onPlay)
                .semantics { if (spoken != null) stateDescription = spoken }
                .padding(start = metrics.contentStart),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(
                url = entry.artworkUrl.orEmpty(),
                title = entry.episodeTitle.orEmpty(),
                fallbackUrl = podcastArtworkFallback(entry.podcastName),
                downloaded = false,
                badgeSize = 0.dp,
                cornerRadius = metrics.coverRadius,
                decodeSize = cover,
                modifier = Modifier.size(cover),
            )
            Spacer(Modifier.width(metrics.coverGap))
            NookRowText(
                cleanEpisodeTitle(entry.episodeTitle.orEmpty()).composed(),
                metrics,
                Modifier.weight(1f),
                current = isCurrent,
                dimmed = entry.completed == true && !isCurrent,
                titleScale = if (isCurrent) CURRENT_TITLE else 1f,
            ) {
                EpisodeRowMetaLine(
                    durationSeconds = entry.durationSeconds,
                    listenedSeconds = entry.listenDurationSeconds,
                    completed = entry.completed == true && !isCurrent,
                    downloaded = downloadState == EpisodeDownloadState.DOWNLOADED,
                    downloading = downloadState == EpisodeDownloadState.QUEUED || downloadState == EpisodeDownloadState.DOWNLOADING,
                    downloadProgress = downloadProgress,
                    current = isCurrent,
                    // What is left stands alone in the lit row; its podcast is in the player and the mini player.
                    name = entry.podcastName.takeUnless { isCurrent },
                    date = null,
                    labels = LocalEpisodeLabels.current[entry.episodeId].orEmpty(),
                    metrics = metrics,
                )
            }
            QueueRowEnd(
                startsAt = startsAt.takeUnless { isCurrent },
                scale = scale,
                key = entry.episodeId,
                dragging = dragging,
                onDragStart = onDragStart,
                onDrag = onDrag,
                onDragEnd = onDragEnd,
                onDragCancel = onDragCancel,
            ) { close ->
                NookMenuItem(stringResource(R.string.move_up), { close(); onMoveUp() }, icon = NookIcons.ArrowUp, enabled = canMoveUp)
                NookMenuItem(stringResource(R.string.move_down), { close(); onMoveDown() }, icon = NookIcons.ArrowDown, enabled = canMoveDown)
                onHide?.let { hide -> NookMenuItem(stringResource(R.string.episode_hide), { close(); hide() }, icon = NookIcons.Shelf) }
                if (downloadState == EpisodeDownloadState.DOWNLOADED) {
                    NookMenuItem(stringResource(R.string.delete_download), { close(); onDeleteDownload() }, icon = NookIcons.Trash, destructive = true)
                } else if (downloadState == EpisodeDownloadState.NOT_DOWNLOADED || downloadState == EpisodeDownloadState.FAILED) {
                    NookMenuItem(stringResource(R.string.download_episode), { close(); onDownload() }, icon = NookIcons.DownloadLine)
                }
                NookMenuItem(stringResource(R.string.remove_from_queue), { close(); onRemove() }, icon = NookIcons.QueueRemove, destructive = true)
            }
        }
    }
}

/** The time over the grip. The whole end of the row is the handle: drag to reorder, tap for the menu. */
@Composable
private fun QueueRowEnd(
    startsAt: String?,
    scale: Float,
    key: Any,
    dragging: Boolean,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
    onDragCancel: () -> Unit,
    menu: @Composable (close: () -> Unit) -> Unit,
) {
    val colors = LocalNookastColors.current
    val haptics = LocalHapticFeedback.current
    val description = stringResource(R.string.reorder_episode)
    var open by remember { mutableStateOf(false) }
    // The gesture outlives a move: it must see the row's place as it is now, not as at the first touch.
    val start by rememberUpdatedState(onDragStart)
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    val cancel by rememberUpdatedState(onDragCancel)
    Box(Modifier.fillMaxHeight()) {
        Column(
            Modifier
                .fillMaxHeight()
                .widthIn(min = 54.dp * scale)
                .pointerInput(key) {
                    // The grip moves with the row, so the speed is counted from the steps, not from the places.
                    val speed = VelocityTracker()
                    var way = 0f
                    var movedAt = 0L
                    detectDragGestures(
                        onDragStart = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            speed.resetTracking()
                            way = 0f
                            start()
                        },
                        // A finger that has stopped throws nothing: the tracker does not hear of the pause.
                        onDragEnd = { end(if (SystemClock.uptimeMillis() - movedAt > STILL_MS) 0f else speed.calculateVelocity().y) },
                        onDragCancel = { cancel() },
                        onDrag = { change, amount ->
                            change.consume()
                            way += amount.y
                            movedAt = change.uptimeMillis
                            speed.addPosition(change.uptimeMillis, Offset(0f, way))
                            drag(amount.y)
                        },
                    )
                }
                // No ripple on a grip: the menu that opens is the feedback.
                .clickable(interactionSource = null, indication = null, role = Role.Button) { open = true }
                .semantics { contentDescription = description }
                .padding(start = 8.dp * scale, end = 12.dp * scale),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.End,
        ) {
            if (startsAt != null) {
                Text(
                    startsAt,
                    style = NookType.label.scaled(scale).copy(fontFeatureSettings = "tnum"),
                    color = colors.textSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Icon(
                NookIcons.GripLines,
                contentDescription = null,
                tint = colors.textSecondary.copy(alpha = if (dragging) 1f else 0.5f),
                modifier = Modifier.size(18.dp * scale),
            )
        }
        NookMenu(open, { open = false }) { menu { open = false } }
    }
}

/** How much taller the current row is. */
private val CURRENT_EXTRA = 28.dp
private const val CURRENT_TITLE = 16f / 15f

/** How long a finger must rest for the row to be laid down, not thrown. */
private const val STILL_MS = 40L
