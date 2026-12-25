package ru.e1173.nookast

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ru.e1173.nookast.app.AppGraph
import ru.e1173.nookast.app.storageErrorHandler
import ru.e1173.nookast.core.errors.bestEffort
import ru.e1173.nookast.core.session.SessionLossReason
import ru.e1173.nookast.core.sync.AccountIdentity
import ru.e1173.nookast.core.sync.SyncRepositories
import ru.e1173.nookast.sync.SyncWorkScheduler
import ru.e1173.nookast.sync.ReadCacheWorkScheduler

class NookastApplication : Application() {
    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + storageErrorHandler("start"))

    val graph: AppGraph by lazy { AppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        SyncRepositories.install(this)
        CrashReportStore(this).install()
        // BL-023: a media button with an empty package must not crash the app, from a cold start on.
        ru.e1173.nookast.player.EmptyPackageButtonGuard.install {
            startupScope.launch(Dispatchers.IO) {
                graph.controlJournal.record(ru.e1173.nookast.diagnostics.ControlJournal.Category.MEDIA_KEY) {
                    "media button with an empty package dropped (BL-023)"
                }
            }
        }
        // Decrypt the session once, off the main thread, before any screen or service needs it.
        startupScope.launch(Dispatchers.IO) {
            graph.session.warmUp()
            // A session that cannot be read for now is not a missing one: the first pass that has it settles this.
            val state = graph.session.state.value
            if (state.session != null || state.lossReason != SessionLossReason.TEMPORARILY_UNAVAILABLE) {
                graph.queueAddPosition.begin(state.session?.let { AccountIdentity.of(it).fingerprint })
            }
            // Before anything can ask for a download: what the last process left unfinished.
            graph.downloads.settleInterrupted()
            // Read their flags from disk; the first key event must not do that on Main.
            graph.controlJournal
            graph.legacyMetadataBroadcast
            // «All signals» is offered on a known head unit only (BL-102).
            if (ru.e1173.nookast.player.KnownHeadUnits.current(this@NookastApplication) != null) {
                ru.e1173.nookast.diagnostics.SignalRecorder(this@NookastApplication, graph.controlJournal, graph.signalJournal)
                    .follow(startupScope)
            }
            graph.syncScheduler.start()
        }
        // On-device download cleanup (DEC-064): at start and on every return to the app; the runner
        // itself keeps it to once in ten minutes.
        startupScope.launch(Dispatchers.Main) {
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(
                object : androidx.lifecycle.DefaultLifecycleObserver {
                    override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                        startupScope.launch(Dispatchers.IO) { bestEffort { graph.downloadCleanup.run() } }
                    }
                },
            )
        }
        // Periodic work is durable but is not needed before the first useful frame.
        startupScope.launch {
            SyncWorkScheduler.ensurePeriodic(this@NookastApplication)
            ReadCacheWorkScheduler.ensurePeriodic(this@NookastApplication)
            ru.e1173.nookast.update.Updater.load(this@NookastApplication)
            if (ru.e1173.nookast.update.Updater.state.value.mode != ru.e1173.nookast.update.UpdateMode.OFF) {
                ru.e1173.nookast.update.UpdateScheduler.ensure(this@NookastApplication)
                ru.e1173.nookast.update.UpdateScheduler.checkIfStale(this@NookastApplication)
            }
        }
    }
}

class CrashReportStore(context: Context) {
    private val reportFile = File(context.filesDir, REPORT_FILE_NAME)

    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is RecordingExceptionHandler) return
        Thread.setDefaultUncaughtExceptionHandler(
            RecordingExceptionHandler(reportFile, previous),
        )
    }

    fun read(): String? = runCatching {
        reportFile.takeIf(File::isFile)?.readText(Charsets.UTF_8)?.takeIf(String::isNotBlank)
    }.getOrNull()

    fun clear() {
        if (reportFile.isFile) reportFile.delete()
    }

    private class RecordingExceptionHandler(
        private val reportFile: File,
        private val previous: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            runCatching {
                val header = buildString {
                    appendLine("Nookast ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("Time: ${Instant.now()}")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("Android: ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT}")
                    appendLine("Thread: ${thread.name}")
                    appendLine()
                }
                val report = sanitizeCrashReport(header + error.stackTraceToString())
                reportFile.parentFile?.mkdirs()
                reportFile.writeText(report, Charsets.UTF_8)
            }.onFailure {
                // Out of memory the full report may not fit: the error's name still says what happened.
                bestEffort { reportFile.writeText("Nookast ${BuildConfig.VERSION_NAME}\n${error.javaClass.name}\n", Charsets.UTF_8) }
            }
            previous?.uncaughtException(thread, error)
                ?: android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    private companion object {
        const val REPORT_FILE_NAME = "last-crash.txt"
    }
}

internal const val MAX_CRASH_REPORT_CHARS = 64 * 1024
private val API_KEY_PATTERN = Regex("(?i)(api[_-]?key[=: ]+)[^&\\s]+")
private val AUTHORIZATION_PATTERN = Regex("(?i)(authorization[=: ]+)[^\\r\\n]+")

// JSON values under any key that names a secret: "api_key", "rss_key", "token", "password"...
private val JSON_SECRET_PATTERN =
    Regex("(?i)(\"[a-z0-9_]*(?:key|token|secret|auth|password)[a-z0-9_]*\"\\s*:\\s*)\"[^\"]*\"")

// Query and form parameters: token=..., password=..., rss_key=... (api_key is handled above).
private val PARAM_SECRET_PATTERN = Regex("(?i)\\b((?:[a-z_]*token|secret|password|rss[_-]?key)=)[^&\\s\"]+")
private val URL_HOST_PATTERN = Regex("(?i)\\b(https?://)([^/\\s:\"'?#]+)")

/**
 * Crash reports leave the device by the user's copy (X-06): secrets are removed and every URL host
 * is replaced by a short hash, so a report names neither the server nor the feeds.
 */
internal fun sanitizeCrashReport(report: String): String = report
    .replace(API_KEY_PATTERN, "\$1<redacted>")
    .replace(AUTHORIZATION_PATTERN, "\$1<redacted>")
    .replace(JSON_SECRET_PATTERN, "\$1\"<redacted>\"")
    .replace(PARAM_SECRET_PATTERN, "\$1<redacted>")
    .replace(URL_HOST_PATTERN) { match -> match.groupValues[1] + "host-" + hostHash(match.groupValues[2]) }
    .take(MAX_CRASH_REPORT_CHARS)

private fun hostHash(host: String): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(host.lowercase().toByteArray())
    .take(4)
    .joinToString("") { "%02x".format(it) }
