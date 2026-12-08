package ru.e1173.nookast.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import java.time.Instant
import ru.e1173.nookast.BuildConfig
import ru.e1173.nookast.MAX_CRASH_REPORT_CHARS
import ru.e1173.nookast.sanitizeCrashReport

/** How the previous run ended, when the crash handler could not write a report of it. */
enum class ExitKind {
    /** The app stopped responding and the system closed it (ANR). */
    FROZE,

    /** A crash in native code: the Java handler never runs. */
    NATIVE_CRASH,

    /** A Java crash whose report the handler failed to write (out of memory, say). */
    CRASH,
}

data class ExitReport(val kind: ExitKind, val text: String, val timestampMs: Long)

/** One exit as the system recorded it, without the Android type, so the choice is testable. */
internal data class ExitRecord(
    val reason: Int,
    val timestampMs: Long,
    val processName: String,
    val description: String?,
    val status: Int,
    val pssKb: Long,
    val rssKb: Long,
)

/**
 * The exit to offer a report for: the newest bad exit of the app's own process since the last one
 * handled (at most [MAX_EXIT_AGE_MS] ago). Not only the very last exit: a media client may start
 * the player's service again right after an ANR, and that run may end in a plain kill. A Java crash
 * counts only when the crash handler saved nothing, and never on the first run with this check
 * ([lastHandledMs] 0), when its report may already have been read and cleared. [records] are
 * newest first, as the system gives them.
 */
internal fun reportableExit(
    records: List<ExitRecord>,
    processName: String,
    lastHandledMs: Long,
    nowMs: Long,
    crashReportSaved: Boolean,
): Pair<ExitRecord, ExitKind>? {
    val floor = maxOf(lastHandledMs, nowMs - MAX_EXIT_AGE_MS)
    return records.asSequence()
        .filter { it.processName == processName && it.timestampMs > floor }
        .mapNotNull { record ->
            val kind = when (record.reason) {
                ApplicationExitInfo.REASON_ANR -> ExitKind.FROZE
                ApplicationExitInfo.REASON_CRASH_NATIVE -> ExitKind.NATIVE_CRASH
                ApplicationExitInfo.REASON_CRASH -> ExitKind.CRASH.takeUnless { crashReportSaved || lastHandledMs == 0L }
                else -> null
            }
            kind?.let { record to it }
        }
        .firstOrNull()
}

/** An exit older than this is no longer offered: the user would not connect it to anything. */
internal const val MAX_EXIT_AGE_MS = 7L * 24 * 60 * 60 * 1_000

/**
 * An ANR trace lists every thread; the main thread is the one that froze, so it goes first and
 * survives the report's length cap.
 */
internal fun mainThreadFirst(trace: String): String {
    val start = MAIN_THREAD_HEADER.find(trace)?.range?.first ?: return trace
    val end = trace.indexOf("\n\n", start).let { if (it < 0) trace.length else it }
    val main = trace.substring(start, end).trimStart('\n')
    val rest = trace.removeRange(start, end)
    return main + "\n\n" + rest
}

private val MAIN_THREAD_HEADER = Regex("(?m)^\"main\" ")

internal fun formatExitReport(record: ExitRecord, kind: ExitKind, trace: String?): String = buildString {
    appendLine("Nookast ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    appendLine("Exit: ${kind.name}")
    appendLine("Time: ${Instant.ofEpochMilli(record.timestampMs)}")
    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
    appendLine("Android: ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT}")
    record.description?.takeIf(String::isNotBlank)?.let { appendLine("Description: $it") }
    appendLine("Status: ${record.status}")
    appendLine("Memory: pss ${record.pssKb / 1024} MB, rss ${record.rssKb / 1024} MB")
    if (!trace.isNullOrBlank()) {
        appendLine()
        // Cut before the secret filters run: they need not read half a megabyte of other threads.
        append(mainThreadFirst(trace).take(MAX_CRASH_REPORT_CHARS))
    }
}.let(::sanitizeCrashReport)

/**
 * Exits the crash handler cannot see (user, 7.12.2026: the player froze and closed, and no report
 * was offered): an ANR, a native crash, or a Java crash whose report could not be written. Android
 * keeps them since 11; the next start offers the same report screen as a crash.
 */
class ExitReasonReports(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /**
     * The report of how an earlier run ended, if it is one to offer. It reads the system's records
     * and may read a trace, so call it off the main thread; the answer is kept for the process, so
     * recreating the screen (a theme change, a rotation) does not read again.
     */
    fun read(): ExitReport? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        synchronized(Companion) {
            if (!checked) {
                pending = runCatching { readNow() }.getOrNull()
                checked = true
            }
            return pending
        }
    }

    /** [report] is dealt with: it and every exit before it are not offered again. */
    fun markHandled(report: ExitReport) {
        synchronized(Companion) { pending = null }
        handleThrough(report.timestampMs)
    }

    /**
     * The crash handler's own report was shown: the system's record of that crash is dealt with.
     * An ANR after it stays to be offered on the next start.
     */
    fun markCrashHandled() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching { exits().firstOrNull { it.reason == ApplicationExitInfo.REASON_CRASH }?.timestamp }
            .getOrNull()
            ?.let(::handleThrough)
    }

    private fun handleThrough(timestampMs: Long) {
        if (timestampMs > preferences.getLong(KEY_HANDLED_MS, 0L)) preferences.edit { putLong(KEY_HANDLED_MS, timestampMs) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun readNow(): ExitReport? {
        val exits = exits()
        val records = exits.map { info ->
            ExitRecord(info.reason, info.timestamp, info.processName, info.description, info.status, info.pss, info.rss)
        }
        val handled = preferences.getLong(KEY_HANDLED_MS, 0L)
        val now = System.currentTimeMillis()
        val chosen = reportableExit(records, appContext.applicationInfo.processName, handled, now, crashReportSaved = false)
        if (chosen == null) {
            // The first run with nothing to offer starts the history here, so later crashes count.
            if (handled == 0L) preferences.edit { putLong(KEY_HANDLED_MS, now) }
            return null
        }
        val (record, kind) = chosen
        // Only an ANR leaves a text trace; a native crash's is a binary tombstone.
        val trace = if (kind == ExitKind.FROZE) {
            exits.first { it.timestamp == record.timestampMs }.readTrace()
        } else {
            null
        }
        return ExitReport(kind, formatExitReport(record, kind, trace), record.timestampMs)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun exits(): List<ApplicationExitInfo> =
        appContext.getSystemService(ActivityManager::class.java)
            ?.getHistoricalProcessExitReasons(appContext.packageName, 0, MAX_EXITS)
            .orEmpty()
            .filter { it.processName == appContext.applicationInfo.processName }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun ApplicationExitInfo.readTrace(): String? = runCatching {
        traceInputStream?.use { stream ->
            val buffer = ByteArray(MAX_TRACE_BYTES)
            var read = 0
            while (read < buffer.size) {
                val n = stream.read(buffer, read, buffer.size - read)
                if (n < 0) break
                read += n
            }
            String(buffer, 0, read, Charsets.UTF_8)
        }
    }.getOrNull()

    private companion object {
        const val PREFERENCES = "exit_reports"
        const val KEY_HANDLED_MS = "handled_exit_ms"

        // All the system keeps: a media client may restart and lose the player's process many times
        // after an ANR; the age limit in [reportableExit] bounds what counts.
        const val MAX_EXITS = 0
        const val MAX_TRACE_BYTES = 512 * 1024

        @Volatile var checked = false

        @Volatile var pending: ExitReport? = null
    }
}
