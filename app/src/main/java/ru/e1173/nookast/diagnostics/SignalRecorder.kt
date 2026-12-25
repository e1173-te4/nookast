package ru.e1173.nookast.diagnostics

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import androidx.core.content.ContextCompat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * «Все сигналы» (BL-102): while the journal records and the switch of [signals] is on, writes what
 * the system reports to the journal's second file. With the switch off nothing is registered.
 * Every value goes through [SignalRedaction]. No permission is asked for: what needs one is
 * written as unavailable.
 */
internal class SignalRecorder(
    context: Context,
    private val journal: ControlJournal,
    private val signals: ControlJournal,
) {
    private val context = context.applicationContext
    private var session: Session? = null

    fun follow(scope: CoroutineScope) {
        scope.launch {
            combine(journal.recording, signals.recording) { main, own -> main && own }
                .distinctUntilChanged()
                .collect { on ->
                    session?.close()
                    session = if (on) Session() else null
                }
        }
    }

    private fun write(message: String) = signals.record(ControlJournal.Category.SIGNAL, message)

    /** Everything registered for one stretch of recording; [close] takes all of it back. */
    private inner class Session {
        private val thread = HandlerThread("signals").apply { start() }
        private val handler = Handler(thread.looper)
        private val limiter = SignalLimiter()
        private val undo = ArrayList<() -> Unit>()
        private val sensorStats = HashMap<String, FloatArray>()
        private var threadTicks = HashMap<String, Long>()

        init {
            handler.post {
                attempt("inventory") { inventory() }
                attempt("broadcasts") { broadcasts() }
                attempt("settings") { settingsObserver() }
                attempt("sensors") { sensors() }
                attempt("audio devices") { audioDevices() }
                attempt("thermal") { thermal() }
                attempt("memory") { memory() }
                handler.postDelayed(::sample, SAMPLE_MS)
            }
        }

        fun close() {
            handler.post {
                handler.removeCallbacksAndMessages(null)
                undo.forEach { runCatching(it) }
                thread.quitSafely()
            }
        }

        private inline fun attempt(what: String, block: () -> Unit) {
            runCatching(block).onFailure { write("$what unavailable: ${it.javaClass.simpleName}") }
        }

        private fun live(key: String, message: () -> String) {
            val dropped = limiter.admit(key, SystemClock.elapsedRealtime()) ?: return
            write(if (dropped == 0) message() else "${message()} (+$dropped left out)")
        }

        private fun inventory() {
            val packages = context.packageManager
            packages.systemAvailableFeatures.forEach { write("feature ${it.name ?: "gl ${it.reqGlEsVersion}"}") }
            packages.systemSharedLibraryNames.orEmpty().forEach { write("library $it") }
            context.getSystemService(SensorManager::class.java)?.getSensorList(Sensor.TYPE_ALL)
                ?.forEach { write("sensor type=${it.type} ${it.stringType} vendor=${it.vendor}") }
            InputDevice.getDeviceIds().toList().mapNotNull(InputDevice::getDevice).forEach {
                // A device's own name can be a Bluetooth name the user chose.
                write("input sources=0x${Integer.toHexString(it.sources)} virtual=${it.isVirtual} external-vendor=${it.vendorId}")
            }
            context.getSystemService(DisplayManager::class.java)?.displays?.forEach {
                write("display ${it.displayId} ${it.mode.physicalWidth}x${it.mode.physicalHeight} ${it.refreshRate}Hz flags=${it.flags}")
            }
            attempt("getprop") {
                val process = ProcessBuilder("getprop").start()
                process.inputStream.bufferedReader().forEachLine { line ->
                    val match = PROPERTY_LINE.matchEntire(line) ?: return@forEachLine
                    write("prop ${SignalRedaction.property(match.groupValues[1], match.groupValues[2])}")
                }
            }
            SETTINGS_TABLES.forEach { (table, uri) ->
                attempt("settings $table") {
                    context.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)!!.use { rows ->
                        while (rows.moveToNext()) write("setting $table ${SignalRedaction.setting(rows.getString(0), rows.getString(1))}")
                    }
                }
            }
            attempt("car api") { carProperties() }
        }

        /** `android.car` through reflection: the library exists on automotive images only. */
        private fun carProperties() {
            val car = Class.forName("android.car.Car")
            val instance = car.getMethod("createCar", Context::class.java).invoke(null, context)
            try {
            val manager = car.getMethod("getCarManager", String::class.java).invoke(instance, "property")!!
            val configs = manager.javaClass.getMethod("getPropertyList").invoke(manager) as List<*>
            write("car api: ${configs.size} properties readable without extra permissions")
            val names = runCatching { Class.forName("android.car.VehiclePropertyIds").getMethod("toString", Int::class.javaPrimitiveType) }.getOrNull()
            val get = manager.javaClass.getMethod("getProperty", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            configs.filterNotNull().forEach { config ->
                val id = config.javaClass.getMethod("getPropertyId").invoke(config) as Int
                val name = names?.invoke(null, id) as? String ?: "0x${Integer.toHexString(id)}"
                val value = runCatching {
                    val property = get.invoke(manager, id, 0)!!
                    property.javaClass.getMethod("getValue").invoke(property)
                }
                write("car ${value.fold({ SignalRedaction.field(name, it) }, { "$name unavailable" })}")
            }
            } finally {
                car.getMethod("disconnect").invoke(instance)
            }
        }

        private fun broadcasts() {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    live(intent.action.orEmpty()) {
                        // Before API 33 the first look unpacks the whole bundle, and another app's class is not here.
                        val fields = runCatching {
                            val extras = intent.extras
                            extras?.keySet().orEmpty().joinToString(" ") {
                                @Suppress("DEPRECATION")
                                SignalRedaction.field(it, runCatching { extras!!.get(it) }.getOrNull())
                            }
                        }.getOrDefault("extras unreadable")
                        "broadcast ${intent.action} $fields"
                    }
                }
            }
            val actions = SYSTEM_ACTIONS + attemptVendorActions()
            val filter = IntentFilter().apply { actions.forEach(::addAction) }
            // Exported: the vendor's apps are other applications.
            ContextCompat.registerReceiver(context, receiver, filter, null, handler, ContextCompat.RECEIVER_EXPORTED)
            write("listening to ${actions.size} broadcast actions")
            undo += { context.unregisterReceiver(receiver) }
        }

        /**
         * Android gives no subscription to every broadcast, so the vendor's action names are read
         * from the manifests of the packages this app is allowed to see.
         */
        private fun attemptVendorActions(): List<String> {
            val found = LinkedHashSet<String>()
            val packages = context.packageManager.getInstalledPackages(0).map { it.packageName }
                .filter { name -> VENDOR_PREFIXES.any(name::startsWith) }
            write("vendor packages visible: ${packages.size}")
            packages.forEach { name ->
                attempt("manifest of $name") {
                    context.createPackageContext(name, 0).assets.openXmlResourceParser("AndroidManifest.xml").use { xml ->
                        while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                            if (xml.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && xml.name == "action") {
                                val action = xml.getAttributeValue("http://schemas.android.com/apk/res/android", "name")
                                if (action != null && VENDOR_PREFIXES.any(action::startsWith)) found += action
                            }
                        }
                    }
                }
            }
            found.forEach { write("vendor action $it") }
            return found.toList()
        }

        private fun settingsObserver() {
            val observer = object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    val name = uri?.lastPathSegment ?: return
                    val table = uri.pathSegments.firstOrNull() ?: return
                    live("$table/$name") {
                        val value = runCatching {
                            when (table) {
                                "system" -> Settings.System.getString(context.contentResolver, name)
                                "global" -> Settings.Global.getString(context.contentResolver, name)
                                else -> Settings.Secure.getString(context.contentResolver, name)
                            }
                        }.getOrNull()
                        "setting changed $table ${SignalRedaction.setting(name, value)}"
                    }
                }
            }
            SETTINGS_TABLES.forEach { (_, uri) -> context.contentResolver.registerContentObserver(uri, true, observer) }
            undo += { context.contentResolver.unregisterContentObserver(observer) }
        }

        /** Sensors are summed up over a [SAMPLE_MS] stretch, not written event by event. */
        private fun sensors() {
            val manager = context.getSystemService(SensorManager::class.java) ?: return
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val value = event.values.firstOrNull() ?: return
                    val stats = sensorStats.getOrPut("${event.sensor.type} ${event.sensor.stringType}") {
                        floatArrayOf(0f, value, value)
                    }
                    stats[0] += 1f
                    stats[1] = minOf(stats[1], value)
                    stats[2] = maxOf(stats[2], value)
                }

                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            }
            manager.getSensorList(Sensor.TYPE_ALL).forEach { sensor ->
                attempt("sensor ${sensor.stringType}") {
                    manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler)
                }
            }
            undo += { manager.unregisterListener(listener) }
        }

        private fun audioDevices() {
            val audio = context.getSystemService(AudioManager::class.java) ?: return
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) =
                    write("audio devices added ${added.joinToString { "type=${it.type} sink=${it.isSink}" }}")

                override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) =
                    write("audio devices removed ${removed.joinToString { "type=${it.type} sink=${it.isSink}" }}")
            }
            audio.registerAudioDeviceCallback(callback, handler)
            undo += { audio.unregisterAudioDeviceCallback(callback) }
        }

        private fun thermal() {
            if (Build.VERSION.SDK_INT < 29) return write("thermal unavailable: below API 29")
            val power = context.getSystemService(PowerManager::class.java) ?: return
            val listener = PowerManager.OnThermalStatusChangedListener { write("thermal status=$it") }
            power.addThermalStatusListener(handler::post, listener)
            undo += { power.removeThermalStatusListener(listener) }
        }

        private fun memory() {
            val callbacks = object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) = write("trim memory level=$level")
                override fun onConfigurationChanged(config: Configuration) =
                    write("configuration night=${config.uiMode and Configuration.UI_MODE_NIGHT_MASK} width=${config.screenWidthDp} scale=${config.fontScale}")

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() = write("low memory")
            }
            context.registerComponentCallbacks(callbacks)
            undo += { context.unregisterComponentCallbacks(callbacks) }
        }

        /** Sensor sums, free memory and the threads of this app that used the processor. */
        private fun sample() {
            sensorStats.forEach { (name, stats) -> write("sensor $name n=${stats[0].toInt()} min=${stats[1]} max=${stats[2]}") }
            sensorStats.clear()
            attempt("memory info") {
                val info = ActivityManager.MemoryInfo()
                context.getSystemService(ActivityManager::class.java)!!.getMemoryInfo(info)
                write("memory free=${info.availMem / MB}MB low=${info.lowMemory}")
            }
            attempt("threads") {
                val now = HashMap<String, Long>()
                val used = ArrayList<Pair<String, Long>>()
                File("/proc/self/task").listFiles().orEmpty().forEach { task ->
                    val stat = runCatching { File(task, "stat").readText() }.getOrNull() ?: return@forEach
                    val name = SignalRedaction.thread(stat.substringAfter('(').substringBeforeLast(')'))
                    // utime and stime are the 14th and 15th fields; the list starts after the 2nd.
                    val fields = stat.substringAfterLast(") ").split(' ')
                    val ticks = fields[11].toLong() + fields[12].toLong()
                    now[task.name] = ticks
                    threadTicks[task.name]?.let { if (ticks > it) used += name to ticks - it }
                }
                threadTicks = now
                val top = used.sortedByDescending { it.second }.take(5)
                if (top.isNotEmpty()) write("cpu ticks ${top.joinToString { "${it.first}=${it.second}" }}")
            }
            handler.postDelayed(::sample, SAMPLE_MS)
        }
    }

    private companion object {
        const val SAMPLE_MS = 10_000L
        const val MB = 1024L * 1024
        val PROPERTY_LINE = Regex("""\[(.*?)]: \[(.*)]""")
        val VENDOR_PREFIXES = listOf("com.desaysv", "com.ts.", "com.chery")
        val SETTINGS_TABLES = listOf(
            "system" to Settings.System.CONTENT_URI,
            "global" to Settings.Global.CONTENT_URI,
            "secure" to Settings.Secure.CONTENT_URI,
        )
        val SYSTEM_ACTIONS = listOf(
            Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF, Intent.ACTION_USER_PRESENT,
            Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, Intent.ACTION_BATTERY_CHANGED,
            Intent.ACTION_HEADSET_PLUG, AudioManager.ACTION_AUDIO_BECOMING_NOISY,
            AudioManager.RINGER_MODE_CHANGED_ACTION, Intent.ACTION_AIRPLANE_MODE_CHANGED,
            "android.net.conn.CONNECTIVITY_CHANGE", Intent.ACTION_SHUTDOWN, Intent.ACTION_DOCK_EVENT,
            Intent.ACTION_DREAMING_STARTED, Intent.ACTION_DREAMING_STOPPED, Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}
