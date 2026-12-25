package ru.e1173.nookast.diagnostics

/**
 * What of a system signal may be written (BL-102, «все сигналы»): the name and type of a field
 * always, its value only for switches and small numbers whose name does not point at a person, a
 * place or one particular device. Text is never written.
 */
internal object SignalRedaction {
    private val PRIVATE_NAME = Regex(
        "(?i)vin|serial|imei|meid|imsi|iccid|mac_?addr|ssid|bssid|address|name|phone|msisdn|number|contact|" +
            "account|e?mail|user|latitude|longitude|location|gps|coord|position|token|key|password|secret|uuid|android_id|addr|" +
            "(?<![a-z])(pin|sn|lat|lng|lon)(?![a-z])",
    )

    /** `getprop` keys whose text says what the firmware is; everything else keeps the key only. */
    private val PUBLIC_PROPERTIES = listOf(
        "ro.build.version.", "ro.product.model", "ro.product.manufacturer", "ro.product.brand", "ro.product.device",
        "ro.board.platform", "ro.hardware", "ro.opengles.", "ro.sf.", "debug.hwui.", "dalvik.vm.heap",
    )

    /** Longer whole numbers may be a serial or a phone number. */
    private const val LARGEST_PLAIN_NUMBER = 1_000_000L

    private val MAC = Regex("[0-9A-Fa-f]{2}([:_-][0-9A-Fa-f]{2}){5}")
    private val LONG_ID = Regex("[0-9a-fA-F]{12,}|[0-9]{6,}")

    /** Threads of the system and of the libraries whose names are fixed words. */
    private val PLAIN_THREADS = listOf(
        "RenderThread", "signals", "control-journal", "arch_disk_io_", "DefaultDispatch", "ExoPlayer:", "Jit thread pool",
        "HeapTaskDaemon", "FinalizerDaemon", "Signal Catcher", "Binder:", "mali-", "hwuiTask", "pool-", "Thread-",
        "u.e1173.nookast",
    )

    /**
     * A thread's name for the journal. A library may name a thread after the server it talks to
     * (OkHttp does), so only the names known to be fixed words pass.
     */
    fun thread(name: String): String = if (PLAIN_THREADS.any(name::startsWith)) name else "other"

    /** A field's own name can carry a device's address or number. */
    private fun safeName(name: String): String = name.replace(MAC, "<mac>").replace(LONG_ID, "<id>")

    fun field(name: String, value: Any?): String {
        val type = value?.javaClass?.simpleName ?: "null"
        val shown = if (PRIVATE_NAME.containsMatchIn(name)) null else when (value) {
            is Boolean -> value.toString()
            is Byte, is Short, is Int, is Long ->
                (value as Number).toLong().takeIf { it in -LARGEST_PLAIN_NUMBER..LARGEST_PLAIN_NUMBER }?.toString()
            else -> null
        }
        return if (shown == null) "${safeName(name)}:$type" else "${safeName(name)}:$type=$shown"
    }

    /** A system setting: the platform hands every value over as text. */
    fun setting(name: String, value: String?): String {
        val parsed: Any? = value?.toLongOrNull() ?: value?.toBooleanStrictOrNull()
        return field(name, parsed ?: value)
    }

    fun property(key: String, value: String): String =
        if (PUBLIC_PROPERTIES.any(key::startsWith)) "$key=$value" else safeName(key)
}

/**
 * Keeps the signals from filling their file and from becoming the load they are looked at for:
 * one line a [keyIntervalMs] for a source and [perSecond] lines a second for all of them. The
 * lines left out are counted and reported with the next one that passes.
 */
internal class SignalLimiter(
    private val keyIntervalMs: Long = 1_000,
    private val perSecond: Int = 20,
) {
    private val lastOfKey = HashMap<String, Long>()
    private var windowStart = 0L
    private var inWindow = 0
    private var dropped = 0

    /** The number of lines left out since the last one, or null when this one is left out too. */
    @Synchronized
    fun admit(key: String, nowMs: Long): Int? {
        if (nowMs - windowStart >= 1_000) {
            windowStart = nowMs
            inWindow = 0
        }
        val last = lastOfKey[key]
        if (inWindow >= perSecond || (last != null && nowMs - last < keyIntervalMs)) {
            dropped++
            return null
        }
        lastOfKey[key] = nowMs
        inWindow++
        return dropped.also { dropped = 0 }
    }
}
