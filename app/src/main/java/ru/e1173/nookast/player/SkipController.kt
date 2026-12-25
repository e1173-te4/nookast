package ru.e1173.nookast.player

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Applies the playing podcast's skips (DEC-083). The intro is skipped where playback starts
 * ([PlaybackItemFactory.startPositionMs]) and here, for items the playlist moves to and for those whose
 * length was not known yet. The ending is skipped by [finish]: marked played, next one started. Only playback that runs into the ending jumps; a seek into it plays on.
 * Runs on the player's main thread.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class SkipController(
    context: Context,
    private val player: () -> ExoPlayer?,
    private val mainScope: CoroutineScope,
    private val podcastIdOf: suspend (MediaItem) -> Int?,
    private val skipOf: (podcastId: Int) -> PodcastSkip,
    /** Brings the server's value in the background. */
    private val refresh: (podcastId: Int) -> Unit,
    /** The next seek is the app's own, not the listener's. */
    private val ownSeek: () -> Unit,
    /** The episode is over, as if it had played out. */
    private val finish: () -> Unit,
) {
    private val preferences = context.getSharedPreferences(PodcastSkipStore.NAME, Context.MODE_PRIVATE)
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (PodcastSkipStore.owns(key)) reload()
    }
    private var podcastId: Int? = null
    private var skip = PodcastSkip()
    private var lookup: Job? = null

    /** The item started before its length was known: its intro is skipped once it is. */
    private var introWaits = false
    private var ending: PlayerMessage? = null
    private var endingAtMs: Long? = null

    fun start() {
        preferences.registerOnSharedPreferenceChangeListener(listener)
        player()?.currentMediaItem?.let { itemChanged(it, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) }
    }

    fun stop() {
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
        lookup?.cancel()
        clearEnding()
    }

    fun itemChanged(item: MediaItem?, reason: Int) {
        lookup?.cancel()
        clearEnding()
        podcastId = null
        introWaits = false
        skip = PodcastSkip()
        if (item == null) return
        lookup = mainScope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching { podcastIdOf(item)?.let { it to skipOf(it) } }.getOrNull()
            } ?: return@launch
            podcastId = found.first
            skip = found.second
            val arrived = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
            introWaits = arrived || item.feedDurationMs() == null
            skipIntro()
            placeEnding()
            refresh(found.first)
        }
    }

    /** Where the current item begins when it is played again. */
    fun startOverMs(): Long = skip.startPosition(0L, player()?.duration?.takeIf { it != C.TIME_UNSET && it > 0 })

    /** The length may have just become known: the ending moves with it. */
    fun lengthKnown() {
        skipIntro()
        placeEnding()
    }

    private fun reload() {
        val id = podcastId ?: return
        mainScope.launch {
            val changed = withContext(Dispatchers.IO) { skipOf(id) }
            if (podcastId != id) return@launch
            skip = changed
            placeEnding()
        }
    }

    private fun skipIntro() {
        if (!introWaits) return
        val player = player() ?: return
        val item = player.currentMediaItem ?: return
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: item.feedDurationMs() ?: return
        introWaits = false
        val position = player.currentPosition
        val start = skip.startPosition(position, duration)
        if (start <= position) return
        ownSeek()
        player.seekTo(start)
    }

    private fun placeEnding() {
        val player = player() ?: return
        val end = skip.endPosition(player.duration.takeIf { it != C.TIME_UNSET })
        if (end == endingAtMs) return
        clearEnding()
        if (end == null) return
        endingAtMs = end
        ending = player.createMessage { _, _ -> endingReached() }
            .setPosition(end)
            .setLooper(Looper.getMainLooper())
            // The listener may go back and run into it again.
            .setDeleteAfterDelivery(false)
            .send()
    }

    private fun endingReached() {
        val player = player() ?: return
        val end = endingAtMs ?: return
        val duration = player.duration
        // The message may arrive after the listener already left the place.
        if (duration == C.TIME_UNSET || player.currentPosition !in (end - LATE_MS)..(end + LATE_MS)) return
        clearEnding()
        finish()
    }

    private fun clearEnding() {
        ending?.cancel()
        ending = null
        endingAtMs = null
    }

    private fun MediaItem.feedDurationMs(): Long? =
        mediaMetadata.extras?.getLong(PlaybackViewModel.EXTRA_DURATION_MS, 0)?.takeIf { it > 0 }

    private companion object {
        const val LATE_MS = 2_000L
    }
}
