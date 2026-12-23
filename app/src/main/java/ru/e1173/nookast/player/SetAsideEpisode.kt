package ru.e1173.nookast.player

import ru.e1173.nookast.core.sync.HiddenEpisodeUndo
import ru.e1173.nookast.data.local.QueueListEntry

/** How long the player offers to bring the episode back (DEC-098). */
const val SET_ASIDE_MS = 8_000L

/**
 * An episode «Not going to listen» took out of the player: all that a return needs. [untilMs] is the end of
 * the offer on the clock since boot, [offerMs] its length. [positionMs] is null when the episode was still
 * being opened: it then resumes where its stored place says.
 */
data class SetAsideEpisode(
    val entry: QueueListEntry,
    val undo: HiddenEpisodeUndo,
    val positionMs: Long?,
    val wasPlaying: Boolean,
    val untilMs: Long,
    val offerMs: Long = SET_ASIDE_MS,
)

/**
 * The place [episodeId] stands at in the player, null while the player still holds another episode: the screen
 * shows the opened one at once, and the old one's position must never be written to it (P0).
 */
internal fun placeInPlayer(episodeId: Int, loadedMediaId: String?, positionMs: Long): Long? =
    positionMs.coerceAtLeast(0).takeIf { loadedMediaId == episodeId.toString() }

/** The queue with [entry] back at [index]; alone when it was never queued (it then plays outside Up Next). */
internal fun List<QueueListEntry>.withReturned(entry: QueueListEntry, index: Int?): List<QueueListEntry> {
    if (index == null) return listOf(entry)
    val others = filter { it.episodeId != entry.episodeId }
    return others.toMutableList().apply { add(index.coerceIn(0, others.size), entry) }
}
