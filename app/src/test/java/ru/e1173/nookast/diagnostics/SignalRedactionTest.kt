package ru.e1173.nookast.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignalRedactionTest {
    @Test
    fun `switches and small numbers keep their value`() {
        assertEquals("screen_brightness:Long=120", SignalRedaction.setting("screen_brightness", "120"))
        assertEquals("plugged:Boolean=true", SignalRedaction.field("plugged", true))
    }

    @Test
    fun `text, fractions and long numbers keep the type only`() {
        assertEquals("gear:String", SignalRedaction.setting("gear", "drive"))
        // A coordinate under a name that says nothing.
        assertEquals("extra_1:Double", SignalRedaction.field("extra_1", 55.751244))
        assertEquals("extra_2:Float", SignalRedaction.field("extra_2", 37.6f))
        // A phone or serial number.
        assertEquals("extra_3:Long", SignalRedaction.setting("extra_3", "79161234567"))
    }

    @Test
    fun `a private name hides even a small number`() {
        listOf("car_vin", "serialno", "bluetooth_address", "wifi_ssid", "device_name", "phone_state", "gps_fix", "android_id")
            .forEach { assertEquals("$it:Integer", SignalRedaction.field(it, 7)) }
    }

    @Test
    fun `a number or address inside a name is masked`() {
        assertEquals("bluetooth_headset_priority_<mac>:Integer=1", SignalRedaction.field("bluetooth_headset_priority_AA:BB:CC:DD:EE:FF", 1))
        assertEquals("sim_<id>:Integer=1", SignalRedaction.field("sim_8970199", 1))
        assertEquals("bt_pin:Integer", SignalRedaction.field("bt_pin", 1234))
    }

    @Test
    fun `a thread named after a server is not written`() {
        assertEquals("RenderThread", SignalRedaction.thread("RenderThread"))
        listOf("OkHttp my.server", "ple.example.com", "192.168.100.200").forEach { assertEquals("other", SignalRedaction.thread(it)) }
    }

    @Test
    fun `properties keep their value only when they describe the firmware`() {
        assertEquals("ro.build.version.sdk=30", SignalRedaction.property("ro.build.version.sdk", "30"))
        assertEquals("ro.serialno", SignalRedaction.property("ro.serialno", "ABC123"))
        assertEquals("persist.sys.owner", SignalRedaction.property("persist.sys.owner", "someone"))
    }

    @Test
    fun `a source is written once a second and all of them have a ceiling`() {
        val limiter = SignalLimiter(keyIntervalMs = 1_000, perSecond = 2)
        assertEquals(0, limiter.admit("a", 5_000))
        assertNull(limiter.admit("a", 5_100))
        assertEquals(1, limiter.admit("b", 5_200))
        assertNull(limiter.admit("c", 5_300))
        assertEquals(1, limiter.admit("a", 6_100))
    }
}
