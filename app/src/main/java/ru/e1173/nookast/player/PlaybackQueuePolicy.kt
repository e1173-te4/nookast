package ru.e1173.nookast.player

import androidx.media3.common.C
import androidx.media3.common.Player

/**
 * Q-31: the queue plays top to bottom and "next" is the episode right below the playing one.
 * Server/Room order is authoritative. An active episode that left the queue (finished early,
 * removed here or on another client) keeps playing in the slot it had, after its nearest
 * surviving neighbour above, so the episode below it stays next. An episode that was never in
 * the queue plays first and is followed by the whole queue.
 */
internal fun desiredPlaybackOrder(
    currentEpisodeId: Int,
    queueEpisodeIds: List<Int>,
    playlistEpisodeIds: List<Int>,
): List<Int> {
    require(currentEpisodeId != 0)
    val queue = queueEpisodeIds.filter { it > 0 && it != currentEpisodeId }.distinct()
    if (currentEpisodeId in queueEpisodeIds) return queueEpisodeIds.filter { it > 0 }.distinct()
    val playingAt = playlistEpisodeIds.indexOf(currentEpisodeId)
    val anchor = if (playingAt > 0) {
        playlistEpisodeIds.subList(0, playingAt).lastOrNull { it in queue }
    } else {
        null
    }
    val insertAt = anchor?.let { queue.indexOf(it) + 1 } ?: 0
    return queue.toMutableList().apply { add(insertAt, currentEpisodeId) }
}

/** The episode that follows [currentEpisodeId] in [order]; after the bottom, the top (Q-31). */
internal fun nextEpisodeId(currentEpisodeId: Int, order: List<Int>): Int? {
    val index = order.indexOf(currentEpisodeId)
    if (index < 0) return order.firstOrNull()
    return (order.drop(index + 1) + order.take(index)).firstOrNull()
}

/** Two or more items wrap from the bottom to the top; a lone episode ends the playback. */
internal fun queueRepeatMode(order: List<Int>): Int =
    if (order.distinct().size > 1) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF

/**
 * The episode the player's own playlist puts after the playing one, or null when none follows. For an
 * episode outside the queue only the playlist knows it: it may hold the slot of a removed row.
 */
internal fun Player.followingEpisodeId(): Int? {
    val index = nextMediaItemIndex
    if (index == C.INDEX_UNSET || index == currentMediaItemIndex) return null
    return getMediaItemAt(index).mediaId.toIntOrNull()
}

/** What "Played" on the playing episode opens next: the same episode the end would (Q-31). */
internal fun episodeAfterMarkedPlayed(
    currentEpisodeId: Int,
    queueEpisodeIds: List<Int>,
    playlistEpisodeIds: List<Int>,
): Int? {
    if (currentEpisodeId == 0) return queueEpisodeIds.firstOrNull { it > 0 }
    val order = desiredPlaybackOrder(currentEpisodeId, queueEpisodeIds, playlistEpisodeIds)
    return nextEpisodeId(currentEpisodeId, order)
}

internal sealed interface PlaylistEdit {
    data class Remove(val index: Int) : PlaylistEdit
    data class Move(val fromIndex: Int, val toIndex: Int) : PlaylistEdit
    data class Insert(val index: Int, val episodeId: Int) : PlaylistEdit
}

/**
 * Produces index-stable incremental edits instead of replacing and preparing the whole playlist,
 * or null when either list has duplicates.
 * Applying these edits keeps the current Media3 item and its buffered stream alive.
 */
internal fun planPlaylistEdits(
    currentEpisodeIds: List<Int>,
    desiredEpisodeIds: List<Int>,
): List<PlaylistEdit>? {
    // RSS-only episodes have negative playback IDs (ADR-0012): any distinct IDs work here (S-16).
    // A playlist with duplicates cannot be edited index-stably; the caller skips this round.
    if (currentEpisodeIds.distinct().size != currentEpisodeIds.size) return null
    if (desiredEpisodeIds.distinct().size != desiredEpisodeIds.size) return null

    val desiredSet = desiredEpisodeIds.toSet()
    val working = currentEpisodeIds.toMutableList()
    val edits = mutableListOf<PlaylistEdit>()

    for (index in working.lastIndex downTo 0) {
        if (working[index] !in desiredSet) {
            edits += PlaylistEdit.Remove(index)
            working.removeAt(index)
        }
    }

    desiredEpisodeIds.forEachIndexed { targetIndex, episodeId ->
        if (working.getOrNull(targetIndex) == episodeId) return@forEachIndexed
        val fromIndex = working.indexOf(episodeId)
        if (fromIndex >= 0) {
            edits += PlaylistEdit.Move(fromIndex, targetIndex)
            working.add(targetIndex, working.removeAt(fromIndex))
        } else {
            edits += PlaylistEdit.Insert(targetIndex, episodeId)
            working.add(targetIndex, episodeId)
        }
    }

    while (working.size > desiredEpisodeIds.size) {
        val index = working.lastIndex
        edits += PlaylistEdit.Remove(index)
        working.removeAt(index)
    }
    check(working == desiredEpisodeIds)
    return edits
}

/**
 * The queue as the player plays it: an episode already played (the server keeps it queued; the
 * web client may leave it there) is skipped, unless it is the one playing. The screen hides the
 * same rows, so the end of an episode and "Played" pick the same next one (Q-31).
 */
internal fun queueIdsForPlayback(
    currentEpisodeId: Int,
    queueEpisodeIds: List<Int>,
    completedEpisodeIds: Set<Int>,
): List<Int> = queueEpisodeIds.filter { it == currentEpisodeId || it !in completedEpisodeIds }
