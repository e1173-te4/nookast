package ru.e1173.nookast.player

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The service's side of the sound processing (audio rework З, DEC-060; volume boost only since
 * DEC-075): which podcast's boost applies, the output route and the limiter line of the popover.
 * Runs on the player's main thread; storage is read there too (SharedPreferences, small and cached)
 * and the podcast of an episode is looked up on IO.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class SoundController(
    private val context: Context,
    private val processor: SoundProcessor,
    private val player: () -> ExoPlayer?,
    private val mainScope: CoroutineScope,
    private val account: () -> String?,
    private val podcastIdOf: suspend (MediaItem) -> Int?,
    private val wideVehicleProfile: Boolean,
) {
    private val store = SoundSettingsStore.open(context)
    private val preferences = SoundSettingsStore.preferences(context)
    private var slot: SoundSlot? = null
    private var mediaId: String? = null
    private var speakerRoute = false
    private var lookup: Job? = null
    private var meterJob: Job? = null
    private var holdingFor = 0L

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> apply() }

    fun start() {
        preferences.registerOnSharedPreferenceChangeListener(listener)
        routeChanged()
        apply()
        player()?.currentMediaItem?.let(::itemChanged)
    }

    fun stop() {
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
        meterJob?.cancel()
        lookup?.cancel()
    }

    /** A new episode is playing: its podcast's boost applies within a second of its start (З12). */
    fun itemChanged(item: MediaItem?, repeat: Boolean = false) {
        if (item != null && !repeat && item.mediaId == mediaId) return
        lookup?.cancel()
        mediaId = item?.mediaId
        if (item == null) return
        lookup = mainScope.launch {
            val podcastId = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { podcastIdOf(item) }.getOrNull() }
            val newSlot = account()?.let { SoundSlot(it, podcastId) }
            slot = newSlot
            SoundSession.update {
                it.copy(slot = newSlot, podcastTitle = item.mediaMetadata.artist?.toString().orEmpty())
            }
            apply()
        }
    }

    fun playingChanged(playing: Boolean) {
        meterJob?.cancel()
        if (!playing) {
            // Paused: the limiter line goes, the format support is current (review of З).
            holdingFor = 0L
            val supported = processor.supported
            SoundSession.update { it.copy(limiterHolding = false, supported = supported) }
            return
        }
        // The limiter line (З13) and the format support, four times a second while playing.
        meterJob = mainScope.launch {
            while (isActive) {
                delay(METER_INTERVAL_MS)
                holdingFor = if (processor.limitingDb > HOLDING_DB) holdingFor + METER_INTERVAL_MS else 0L
                val holding = holdingFor >= HOLDING_FOR_MS
                val supported = processor.supported
                SoundSession.update {
                    if (it.limiterHolding == holding && it.supported == supported) it
                    else it.copy(limiterHolding = holding, supported = supported)
                }
            }
        }
    }

    /** The output route changed (З8): the speaker high-pass follows within 100 ms. */
    fun routeChanged() {
        val manager = context.getSystemService(AudioManager::class.java) ?: return
        val types = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type } }.getOrDefault(emptyList())
        val onSpeaker = speakerProfileActive(types, wideVehicleProfile)
        if (onSpeaker == speakerRoute) return
        speakerRoute = onSpeaker
        apply()
    }

    private fun apply() {
        val podcast = slot?.let(store::podcast) ?: PodcastSound()
        processor.parameters = soundParameters(podcast, speakerRoute)
    }

    private companion object {
        const val METER_INTERVAL_MS = 250L
        const val HOLDING_DB = 6f
        const val HOLDING_FOR_MS = 2_000L
    }
}
