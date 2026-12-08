package ru.e1173.nookast.player

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audio rework З14 g, h: per-podcast storage of the volume boost and the speaker route (DEC-075). */
class SoundSettingsTest {
    private class Memory : SoundKeyValues {
        val map = HashMap<String, Any>()
        override fun int(key: String, default: Int) = map[key] as? Int ?: default
        override fun edit(block: SoundKeyValueEditor.() -> Unit) {
            object : SoundKeyValueEditor {
                override fun put(key: String, value: Int) { map[key] = value }
            }.block()
        }
    }

    private val a = SoundSlot("account", 1)
    private val b = SoundSlot("account", 2)
    private val none = SoundSlot("account", null)

    // g)

    @Test
    fun `values follow the podcast across a queue transition`() {
        val store = SoundSettingsStore(Memory())
        store.setPodcast(a, PodcastSound(volumeDb = 18))
        assertEquals(18, soundParameters(store.podcast(a), speakerRoute = false).volumeDb)
        assertEquals(0, soundParameters(store.podcast(b), speakerRoute = false).volumeDb)
    }

    @Test
    fun `values survive a process restart and stay per account`() {
        val memory = Memory()
        SoundSettingsStore(memory).setPodcast(a, PodcastSound(volumeDb = 7))
        val restarted = SoundSettingsStore(memory)
        assertEquals(7, restarted.podcast(a).volumeDb)
        assertEquals(0, restarted.podcast(SoundSlot("other", 1)).volumeDb)
    }

    @Test
    fun `episodes without a podcast share one slot`() {
        val store = SoundSettingsStore(Memory())
        store.setPodcast(none, PodcastSound(volumeDb = 5))
        assertEquals(5, store.podcast(SoundSlot("account", null)).volumeDb)
        assertEquals(0, store.podcast(a).volumeDb)
    }

    @Test
    fun `values are clamped to their range`() {
        val store = SoundSettingsStore(Memory())
        store.setPodcast(a, PodcastSound(volumeDb = 99))
        assertEquals(30, store.podcast(a).volumeDb)
    }

    @Test
    fun `the boost saved by 1_2_6 survives and the removed effects are ignored`() {
        // The file as 1.2.6 left it (DEC-060 keys): only the volume boost is read back.
        val memory = Memory()
        memory.map["podcast.account.1.volume_db"] = 14
        memory.map["podcast.account.1.mono"] = true
        memory.map["podcast.account.1.even_gain_db"] = 9f
        memory.map["even_loudness"] = true
        memory.map["speech_clarity"] = 3
        memory.map["voice_depth"] = 3
        memory.map["shorten_pauses"] = true
        memory.map["speaker_trim_db"] = 12
        val store = SoundSettingsStore(memory)
        assertEquals(SoundParameters(volumeDb = 14, speakerRoute = true), soundParameters(store.podcast(a), speakerRoute = true))
        // A podcast without a boost stays off even with every old effect switched on.
        assertFalse(soundParameters(store.podcast(b), speakerRoute = true).active)
    }

    @Test
    fun `untouched settings leave the processor off on every route`() {
        // A user who never opens the popover hears exactly the original (test a covers the bits).
        val store = SoundSettingsStore(Memory())
        for (route in listOf(false, true)) {
            assertFalse(soundParameters(store.podcast(a), route).active)
            assertFalse(soundParameters(store.podcast(none), route).active)
        }
    }

    // h)

    @Test
    fun `the speaker profile follows the route`() {
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val earpiece = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        assertTrue(speakerProfileActive(listOf(earpiece, speaker), wideVehicleProfile = false))
        assertFalse(speakerProfileActive(listOf(speaker, AudioDeviceInfo.TYPE_WIRED_HEADPHONES), false))
        assertFalse(speakerProfileActive(listOf(speaker, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP), false))
        assertFalse(speakerProfileActive(listOf(speaker, AudioDeviceInfo.TYPE_BLE_HEADSET), false))
        assertFalse(speakerProfileActive(listOf(speaker, AudioDeviceInfo.TYPE_USB_HEADSET), false))
        assertFalse("never in the wide in-vehicle profile", speakerProfileActive(listOf(speaker), wideVehicleProfile = true))
        assertFalse(speakerProfileActive(emptyList(), false))
    }

    @Test
    fun `the speaker route alone does not switch the processor on`() {
        assertFalse(soundParameters(PodcastSound(), speakerRoute = true).active)
        assertTrue(soundParameters(PodcastSound(volumeDb = 1), speakerRoute = true).active)
    }
}
