package ru.e1173.nookast.data.remote

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ServerSettingsClientTest {
    @Test
    fun parsesTheTwoServerAnswers() {
        val settings = parseServerSettings(
            JSONObject("""{"auto_complete_seconds":60}"""),
            JSONObject("""{"timezone":"Europe/Moscow","hour_pref":12,"date_format":"DMY"}"""),
        )
        assertEquals(ServerSettings(60, "Europe/Moscow", 12, "DMY"), settings)
    }

    @Test
    fun missingOrBrokenValuesFallBackToPinePodsDefaults() {
        val settings = parseServerSettings(
            JSONObject("""{"auto_complete_seconds":-5}"""),
            JSONObject("{}"),
        )
        assertEquals(ServerSettings(0, "UTC", 24, "ISO"), settings)
    }
}
