package ru.e1173.nookast.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import ru.e1173.nookast.data.local.QueueListEntry

/**
 * The player service's own queue follower (SYNC §6.8): with the screen off or the app closed the
 * playlist still follows the Room queue, local and server changes alike. One actor per player,
 * on the player's thread; a newer queue or playing item cancels a round still building items.
 * A failed round never takes the player down: it is reported and the next change retries.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class QueuePlaylistFollower(
    private val player: Player,
    private val queue: Flow<List<QueueListEntry>>,
    private val sync: QueuePlaylistSync,
    private val onFailure: (Throwable) -> Unit,
) {
    // Bumped when the playing item, the playlist or the repeat mode changes: a new open replaced
    // the items, or an external controller switched repeat off the queue's mode.
    private val playerChanges = MutableStateFlow(0)
    private val listener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) playerChanges.value++
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            playerChanges.value++
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            if (repeatMode != queueRepeatMode(player.episodeIds())) playerChanges.value++
        }
    }
    private var job: Job? = null

    /** [scope] must run on the player's application looper (Dispatchers.Main for the service). */
    fun start(scope: CoroutineScope) {
        if (job != null) return
        player.addListener(listener)
        job = scope.launch {
            combine(queue.distinctUntilChanged(), playerChanges) { entries, _ -> entries }
                .mapLatest { entries ->
                    try {
                        sync.synchronize(player, entries)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        onFailure(failure)
                    }
                }
                .retryWhen { cause, _ ->
                    // The Room flow itself failed: report it and subscribe again shortly.
                    onFailure(cause)
                    delay(RETRY_DELAY_MS)
                    true
                }
                .collect {}
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        player.removeListener(listener)
    }

    private fun Player.episodeIds(): List<Int> =
        (0 until mediaItemCount).mapNotNull { index -> getMediaItemAt(index).mediaId.toIntOrNull() }

    private companion object {
        const val RETRY_DELAY_MS = 5_000L
    }
}
