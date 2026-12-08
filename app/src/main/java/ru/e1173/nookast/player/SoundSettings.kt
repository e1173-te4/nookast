package ru.e1173.nookast.player

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioDeviceInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Where a podcast's own sound settings live (З12): this account and this podcast, on this device
 * only — never synced, never through the outbox. Episodes without a podcast share one slot.
 */
data class SoundSlot(val account: String, val podcastId: Int?) {
    internal val key: String get() = "$account.${podcastId ?: NO_PODCAST}"

    private companion object {
        const val NO_PODCAST = "none"
    }
}

/** One podcast's settings: its volume boost (З3). */
data class PodcastSound(
    val volumeDb: Int = 0,
)

/** The few calls the store needs, so it is tested without Android. */
interface SoundKeyValues {
    fun int(key: String, default: Int): Int
    fun edit(block: SoundKeyValueEditor.() -> Unit)
}

interface SoundKeyValueEditor {
    fun put(key: String, value: Int)
}

/**
 * The sound settings (audio rework З, DEC-060; volume boost only since DEC-075). Keys of the removed
 * effects (mono, even loudness and its memory, clarity, depth, shorter pauses, the speaker trim) may
 * still be in the file from 1.2.6 and earlier: nothing reads them.
 */
class SoundSettingsStore(private val values: SoundKeyValues) {
    fun podcast(slot: SoundSlot): PodcastSound = PodcastSound(
        volumeDb = values.int(PODCAST + slot.key + VOLUME, 0).coerceIn(0, SoundParameters.MAX_VOLUME_DB),
    )

    fun setPodcast(slot: SoundSlot, sound: PodcastSound) = values.edit {
        put(PODCAST + slot.key + VOLUME, sound.volumeDb.coerceIn(0, SoundParameters.MAX_VOLUME_DB))
    }

    companion object {
        const val NAME = "sound_settings"
        private const val PODCAST = "podcast."
        private const val VOLUME = ".volume_db"

        fun open(context: Context): SoundSettingsStore =
            SoundSettingsStore(SharedPreferencesKeyValues(context.getSharedPreferences(NAME, Context.MODE_PRIVATE)))

        fun preferences(context: Context): SharedPreferences = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    }
}

internal class SharedPreferencesKeyValues(private val preferences: SharedPreferences) : SoundKeyValues {
    override fun int(key: String, default: Int): Int = preferences.getInt(key, default)
    override fun edit(block: SoundKeyValueEditor.() -> Unit) {
        val editor = preferences.edit()
        object : SoundKeyValueEditor {
            override fun put(key: String, value: Int) { editor.putInt(key, value) }
        }.block()
        editor.apply()
    }
}

/** What the processor does for this podcast and this route (З12). */
fun soundParameters(podcast: PodcastSound, speakerRoute: Boolean): SoundParameters =
    SoundParameters(volumeDb = podcast.volumeDb, speakerRoute = speakerRoute)

/**
 * The built-in speaker profile (З8): only when nothing else plays the sound — no headphones,
 * Bluetooth, USB, HDMI or line output — and never in the wide in-vehicle profile.
 */
fun speakerProfileActive(outputTypes: Collection<Int>, wideVehicleProfile: Boolean): Boolean =
    !wideVehicleProfile && outputTypes.contains(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) &&
        outputTypes.none { it in EXTERNAL_OUTPUTS }

private val EXTERNAL_OUTPUTS = setOf(
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_LINE_ANALOG,
    AudioDeviceInfo.TYPE_LINE_DIGITAL,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_HDMI,
    AudioDeviceInfo.TYPE_HDMI_ARC,
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_ACCESSORY,
    AudioDeviceInfo.TYPE_DOCK,
    AudioDeviceInfo.TYPE_DOCK_ANALOG,
    AudioDeviceInfo.TYPE_AUX_LINE,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_HEARING_AID,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
    AudioDeviceInfo.TYPE_BLE_BROADCAST,
    AudioDeviceInfo.TYPE_HDMI_EARC,
    AudioDeviceInfo.TYPE_REMOTE_SUBMIX,
    AudioDeviceInfo.TYPE_BUS,
)

/** What the popover shows about the playing sound; written by the service. */
data class SoundSessionState(
    val slot: SoundSlot? = null,
    val podcastTitle: String = "",
    val supported: Boolean = true,
    /** The limiter has held more than 6 dB for 2 s («The limiter is holding the peaks»). */
    val limiterHolding: Boolean = false,
)

/** The bridge between the popover and the service's processor, in one process. */
object SoundSession {
    private val mutable = MutableStateFlow(SoundSessionState())
    val state: StateFlow<SoundSessionState> = mutable.asStateFlow()

    internal fun update(transform: (SoundSessionState) -> SoundSessionState) = mutable.update(transform)
}
