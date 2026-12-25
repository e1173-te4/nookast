package ru.e1173.nookast.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * After an episode that was never in the queue nothing starts: it stays in the player as finished, also when
 * the queue has episodes (DEC-105). The queue stays in the playlist behind it, so Next still opens it. An
 * episode that left the queue while it played keeps its place, and the one below it goes on (Q-31).
 *
 * A listener of [player], added before the service's own: by the time the service hears of the stop, the
 * episode is already finished and no pause is written over its completion. On the player's thread.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class FinishedInPlace(
    private val player: ExoPlayer,
    private val preferences: PlaybackPreferences,
    /** Writes that the current episode was played to its end. */
    private val complete: () -> Unit,
    /** Where the current episode begins: the end of its skipped intro. */
    private val startOverMs: () -> Long,
    /** The next seek is the app's own, not the listener's. */
    private val ownSeek: () -> Unit,
) : Player.Listener {
    private var judgedId: Int? = null
    private var wasQueued = false
    private var finishedMediaId: String? = null

    /** Nothing follows the current episode by itself. */
    var stopsHere = false
        private set

    /** The current episode is over and waits here. */
    val holdsCurrent: Boolean
        get() = finishedMediaId != null && finishedMediaId == player.currentMediaItem?.mediaId

    /** The queue as the player's follower sees it, on every change of it or of the current episode. */
    fun queueSeen(currentId: Int, queue: Collection<Int>) {
        if (judgedId != currentId) {
            judgedId = currentId
            wasQueued = false
        }
        if (currentId in queue) wasQueued = true
        stopAfterCurrent(!wasQueued)
    }

    /** Ends the current episode here; false when the queue goes on instead. */
    fun finishHere(): Boolean {
        if (!stopsHere) return false
        if (holdsCurrent) return true
        hold(player.currentMediaItem?.mediaId ?: return false)
        player.pause()
        complete()
        return true
    }

    /** The episode finished before the restart is loaded again. */
    fun restore() {
        player.currentMediaItem?.mediaId?.let(::hold)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady) {
            startOver()
        } else if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
            finishHere()
        }
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason != Player.DISCONTINUITY_REASON_SEEK || !holdsCurrent) return
        // A session answers Play on an ended player with a seek to the start: the same wish as Play here.
        if (newPosition.positionMs == 0L) ownSeek()
        release()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        release()
        // Another episode was opened before the finished one came back: it is no longer the one to restore.
        val id = mediaItem?.mediaId?.toIntOrNull()
        if (id != null && preferences.finishedInPlaceId !in setOf(0, id)) preferences.finishedInPlaceId = 0
        if (id != judgedId) {
            judgedId = null
            stopAfterCurrent(false)
        }
    }

    /** Play on a finished episode plays it again; without the seek the player would go on to the queue. */
    private fun startOver() {
        if (!holdsCurrent) return
        release()
        ownSeek()
        player.seekTo(startOverMs())
    }

    private fun hold(mediaId: String) {
        finishedMediaId = mediaId
        preferences.finishedInPlaceId = mediaId.toIntOrNull() ?: 0
        PlaybackActivity.finishedEpisodeId = mediaId.toIntOrNull()
    }

    private fun release() {
        if (finishedMediaId == null) return
        finishedMediaId = null
        preferences.finishedInPlaceId = 0
        PlaybackActivity.finishedEpisodeId = null
    }

    private fun stopAfterCurrent(stop: Boolean) {
        stopsHere = stop
        if (player.pauseAtEndOfMediaItems != stop) player.pauseAtEndOfMediaItems = stop
        PlaybackActivity.stopsAfterEpisodeId = judgedId.takeIf { stop }
    }
}
