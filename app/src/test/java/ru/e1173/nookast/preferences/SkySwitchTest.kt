package ru.e1173.nookast.preferences

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ru.e1173.nookast.designsystem.SkyMood

/** The switch over the skies (DEC-105): what the user had before it stays as it was. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SkySwitchTest {
    private val app: android.app.Application = RuntimeEnvironment.getApplication()
    private val stored = app.getSharedPreferences("display_preferences", Context.MODE_PRIVATE)
    private fun preferences() = AppPreferencesViewModel(app)

    @Test
    fun `a sky that worked before the update keeps working`() {
        stored.edit().putString("sky_place_mode", "ONCE").putBoolean("sky_evening", false).commit()
        val state = preferences().state.value
        assertTrue(state.skyOn)
        assertTrue(state.skyMorning)
        assertFalse(state.skyEvening)
    }

    @Test
    fun `without a place or with every sky off the switch is off`() {
        assertFalse(preferences().state.value.skyOn)
        stored.edit().clear().putString("sky_place_mode", "ONCE").putBoolean("sky_morning", false).putBoolean("sky_evening", false).putBoolean("sky_white_nights", false).commit()
        assertFalse(preferences().state.value.skyOn)
    }

    @Test
    fun `the switch is decided once`() {
        preferences().setSkyPlaceMode(SkyPlaceMode.ONCE)
        assertFalse("a place alone turns nothing on", preferences().state.value.skyOn)
    }

    @Test
    fun `off and on again keeps what is chosen under it`() {
        val preferences = preferences()
        preferences.setSkyPlaceMode(SkyPlaceMode.AUTO)
        preferences.setSkyPlace(SkyPlace.rough(48.8, 2.3, 7L))
        preferences.setSkyMood(SkyMood.EVENING, false)
        preferences.setSkyOn(true)
        preferences.setSkyOn(false)
        assertEquals(SkyPlaceMode.AUTO, preferences.state.value.skyPlaceMode)
        preferences.setSkyOn(true)
        val state = preferences.state.value
        assertEquals(listOf(true, false, true), listOf(state.skyMorning, state.skyEvening, state.skyPlace != null))
    }

    @Test
    fun `turned on with every sky off it brings them all back`() {
        val preferences = preferences()
        SkyMood.entries.filter { it != SkyMood.NONE }.forEach { preferences.setSkyMood(it, false) }
        preferences.setSkyOn(true)
        with(preferences.state.value) { assertTrue(skyMorning && skyEvening && skyWhiteNights) }
    }

    @Test
    fun `forgetting the place turns the sky off`() {
        val preferences = preferences()
        preferences.setSkyPlace(SkyPlace.rough(48.8, 2.3, 7L))
        preferences.setSkyOn(true)
        preferences.setSkyPlaceMode(SkyPlaceMode.OFF)
        assertFalse(preferences.state.value.skyOn)
        assertNull(preferences.state.value.skyPlace)
    }
}
