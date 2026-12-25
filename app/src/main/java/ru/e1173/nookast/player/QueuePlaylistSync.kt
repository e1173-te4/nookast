package ru.e1173.nookast.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.data.local.QueueListEntry

/**
 * Keeps Media3's playlist aligned with the local-first Room queue (Q-31, SYNC §6.8). The playing
 * item is never interrupted: when it leaves the queue it keeps its slot, so the episode below it
 * stays next. After the bottom the top plays while two or more items remain.
 *
 * Call on the player's application thread; item building runs on IO.
 */
internal class QueuePlaylistSync(
    private val itemFactory: PlaybackItemFactory,
    private val loadSession: suspend () -> AuthSession?,
    /** Told first, before any item is built: whether the playing episode is in the queue decides what its end does. */
    private val queueSeen: (currentEpisodeId: Int, queue: List<Int>) -> Unit = { _, _ -> },
) {
    suspend fun synchronize(player: Player, entries: List<QueueListEntry>) {
        val currentItem = player.currentMediaItem ?: return
        val currentEpisodeId = currentItem.mediaId.toIntOrNull()?.takeIf { it != 0 } ?: return
        queueSeen(currentEpisodeId, entries.map(QueueListEntry::episodeId))
        val playlistIds = player.episodeIds()

        val session = loadSession()
        val queueIds = queueIdsForPlayback(
            currentEpisodeId = currentEpisodeId,
            queueEpisodeIds = entries.map(QueueListEntry::episodeId),
            completedEpisodeIds = entries.filter { it.completed == true }.map(QueueListEntry::episodeId).toSet(),
        )
        val desiredItems = withContext(Dispatchers.IO) {
            val byEpisodeId = entries.mapNotNull { entry ->
                if (entry.episodeId == currentEpisodeId || entry.episodeId !in queueIds) return@mapNotNull null
                if (!itemFactory.isPlayable(entry, session)) return@mapNotNull null
                // A download deleted between the two calls leaves this row out until the next round.
                val item = try {
                    itemFactory.mediaItem(entry, itemFactory.resumePositionMs(entry), session)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (ignored: Exception) {
                    return@mapNotNull null
                }
                entry.episodeId to item
            }.toMap()
            desiredPlaybackOrder(
                currentEpisodeId = currentEpisodeId,
                queueEpisodeIds = queueIds,
                playlistEpisodeIds = playlistIds,
            ).mapNotNull { episodeId ->
                if (episodeId == currentEpisodeId) currentItem else byEpisodeId[episodeId]
            }
        }

        // The queue may have moved on while items were built: only the same playing item applies.
        if (player.currentMediaItem?.mediaId != currentItem.mediaId) return
        val currentIds = player.episodeIds()
        val desiredIds = desiredItems.mapNotNull { it.mediaId.toIntOrNull() }
        if (currentIds != desiredIds) applyEdits(player, currentIds, desiredIds, desiredItems, currentEpisodeId)
        val repeatMode = queueRepeatMode(player.episodeIds())
        if (player.repeatMode != repeatMode) player.repeatMode = repeatMode
    }

    private fun applyEdits(
        player: Player,
        currentIds: List<Int>,
        desiredIds: List<Int>,
        desiredItems: List<MediaItem>,
        currentEpisodeId: Int,
    ) {
        val itemsByEpisodeId = desiredItems.associateBy { it.mediaId.toIntOrNull() }
        val edits = planPlaylistEdits(currentIds, desiredIds) ?: return
        if (edits.size <= MAX_INCREMENTAL_PLAYLIST_EDITS) {
            edits.forEach { edit ->
                when (edit) {
                    is PlaylistEdit.Remove -> player.removeMediaItem(edit.index)
                    is PlaylistEdit.Move -> player.moveMediaItem(edit.fromIndex, edit.toIndex)
                    is PlaylistEdit.Insert -> player.addMediaItem(edit.index, itemsByEpisodeId.getValue(edit.episodeId))
                }
            }
        } else {
            // Many edits: two batch replacements around the playing item (§6.8). Every queue
            // change makes Bluetooth and the head-unit shell re-read the whole queue.
            val currentIndex = player.currentMediaItemIndex
            val desiredCurrent = desiredIds.indexOf(currentEpisodeId).takeIf { it >= 0 } ?: return
            player.replaceMediaItems(
                currentIndex + 1,
                player.mediaItemCount,
                desiredItems.subList(desiredCurrent + 1, desiredItems.size),
            )
            player.replaceMediaItems(0, currentIndex, desiredItems.subList(0, desiredCurrent))
        }
    }

    private fun Player.episodeIds(): List<Int> =
        (0 until mediaItemCount).mapNotNull { index -> getMediaItemAt(index).mediaId.toIntOrNull() }

    private companion object {
        const val MAX_INCREMENTAL_PLAYLIST_EDITS = 3
    }
}
