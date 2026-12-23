package ru.e1173.nookast.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import kotlin.math.abs
import kotlinx.coroutines.delay
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.player.PodcastSkip
import ru.e1173.nookast.player.endPosition
import ru.e1173.nookast.player.queueIdsForPlayback
import ru.e1173.nookast.player.startPosition

/** When each waiting episode begins and when the queue has played through, in ms from now. */
internal data class QueueSchedule(val startsInMs: Map<Int, Long>, val endsInMs: Long?)

/**
 * The queue as the player goes through it (DEC-078): from the current episode down, then from the top;
 * played rows are left out. Each episode takes what is left of it without its skipped ends (DEC-083); the app
 * always plays at normal speed. An episode of unknown length ends the forecast: a guess after it would be a lie.
 * [currentLeftMs] is null while the current episode's length is not known.
 */
internal fun queueSchedule(
    rows: List<QueueListEntry>,
    currentId: Int?,
    followingId: Int?,
    currentLeftMs: Long?,
    skipOf: (QueueListEntry) -> PodcastSkip = { PodcastSkip() },
): QueueSchedule {
    val ids = rows.map(QueueListEntry::episodeId)
    val completed = rows.filter { it.completed == true }.mapTo(mutableSetOf(), QueueListEntry::episodeId)
    val played = queueIdsForPlayback(currentId ?: 0, ids, completed)
    val from = when (currentId) {
        null -> 0
        in played -> played.indexOf(currentId) + 1
        else -> played.indexOf(followingId).coerceAtLeast(0)
    }
    val order = (played.drop(from) + played.take(from)).filter { it != currentId }
    val byId = rows.associateBy(QueueListEntry::episodeId)
    val starts = mutableMapOf<Int, Long>()
    var at: Long? = if (currentId == null) 0L else currentLeftMs
    for (id in order) {
        val start = at ?: break
        starts[id] = start
        at = byId.getValue(id).let { it.leftMs(skipOf(it)) }?.let { start + it }
    }
    return QueueSchedule(starts, at.takeIf { rows.isNotEmpty() })
}

/** What is left to hear of a waiting episode; null when its length is unknown. */
private fun QueueListEntry.leftMs(skip: PodcastSkip): Long? {
    val duration = durationSeconds?.takeIf { it > 0 }?.let { it * 1_000L } ?: return null
    return leftMs(((listenDurationSeconds ?: 0.0) * 1_000).toLong(), duration, skip)
}

internal fun leftMs(positionMs: Long, durationMs: Long, skip: PodcastSkip): Long =
    ((skip.endPosition(durationMs) ?: durationMs) - skip.startPosition(positionMs, durationMs)).coerceAtLeast(0)

/** The skips of a podcast by its name: a queue entry carries no podcast id. */
internal val LocalPodcastSkips = compositionLocalOf<(String?) -> PodcastSkip> { { PodcastSkip() } }

/** The clock times shown beside the rows. */
internal data class QueueTimes(val starts: Map<Int, String> = emptyMap(), val end: String? = null)

/**
 * The queue's clock times, in the phone's 12 or 24 hour form. While it plays they stand still; on a pause
 * they move on with the minutes. [rows] is read as state, so a row being dragged moves them too.
 */
@Composable
internal fun rememberQueueTimes(currentId: Int?, followingId: Int?, rows: () -> List<QueueListEntry>): State<QueueTimes> {
    val context = LocalContext.current
    val position = LocalPlaybackPosition.current
    val skips by rememberUpdatedState(LocalPodcastSkips.current)
    val shownRows by rememberUpdatedState(rows)
    val minute by produceState(0L) {
        while (true) {
            value = System.currentTimeMillis() / MINUTE_MS
            delay(MINUTE_MS - System.currentTimeMillis() % MINUTE_MS + 50)
        }
    }
    val format = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    return remember(currentId, followingId, position, format) {
        val anchor = SteadyTime()
        derivedStateOf {
            minute // on a pause only the clock moves
            val list = shownRows()
            val live = position?.value?.takeIf { it.episodeId == currentId }
            val current = list.firstOrNull { it.episodeId == currentId }
            val duration = live?.durationMs?.takeIf { it > 0 } ?: current?.durationSeconds?.takeIf { it > 0 }?.let { it * 1_000L }
            val left = duration?.let {
                leftMs(live?.positionMs ?: ((current?.listenDurationSeconds ?: 0.0) * 1_000).toLong(), it, skips(current?.podcastName))
            }
            val schedule = queueSchedule(list, currentId, followingId, left) { skips(it.podcastName) }
            val shift = anchor.settle(System.currentTimeMillis() + (left ?: 0L)) - (left ?: 0L)
            fun clock(inMs: Long) = format.format(java.util.Date(shift + inMs))
            QueueTimes(schedule.startsInMs.mapValues { clock(it.value) }, schedule.endsInMs?.let(::clock))
        }
    }
}

/** Holds a time that only trembles with the player's position ticks, so no minute flips to and fro. */
internal class SteadyTime {
    private var heldMs = 0L

    fun settle(nextMs: Long): Long {
        if (abs(nextMs - heldMs) >= TREMBLE_MS) heldMs = nextMs
        return heldMs
    }
}

private const val MINUTE_MS = 60_000L
private const val TREMBLE_MS = 3_000L
