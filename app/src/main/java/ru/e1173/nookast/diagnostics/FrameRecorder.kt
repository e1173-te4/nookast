package ru.e1173.nookast.diagnostics

import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Listens to the activity window's frames while the journal records (BL-102). A popup is a window
 * of its own and is not seen here: the connection card times itself (ui/CardTiming.kt).
 */
internal object FrameRecorder {
    /** The screen on top with the counters as they were when it came up. */
    @Volatile
    private var entered = FrameLog.Screen("Home", PerfCounters.Snapshot())

    /** The screen on top, set by the UI. A name from the app's own code, never user data. */
    var screen: String
        get() = entered.name
        set(name) {
            if (name != entered.name) entered = FrameLog.Screen(name, counters())
        }

    private fun counters() = PerfCounters.snapshot(gcStat("art.gc.gc-count"), gcStat("art.gc.blocking-gc-count"))

    fun follow(activity: ComponentActivity, journal: ControlJournal) {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                journal.recording.collectLatest { recording -> if (recording) listen(activity.window, journal) }
            }
        }
    }

    private suspend fun listen(window: Window, journal: ControlJournal) {
        val thread = HandlerThread("frame-log").apply { start() }
        val handler = Handler(thread.looper)
        // The counters may have been taken long before the journal was turned on.
        entered = FrameLog.Screen(entered.name, counters())
        val log = FrameLog(counters = ::counters, emit = { journal.record(ControlJournal.Category.PERF, it) })
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
            log.frame(
                nowMs = SystemClock.elapsedRealtime(),
                screen = entered,
                totalNs = metrics.getMetric(FrameMetrics.TOTAL_DURATION),
                mainNs = metrics.sum(MAIN),
                renderNs = metrics.sum(RENDER),
                dropped = dropped,
            )
        }
        window.addOnFrameMetricsAvailableListener(listener, handler)
        try {
            awaitCancellation()
        } finally {
            window.removeOnFrameMetricsAvailableListener(listener)
            // The last visit is written on the listener's thread, after the frames already queued.
            handler.post { log.flush() }
            thread.quitSafely()
        }
    }

    private fun FrameMetrics.sum(metrics: IntArray): Long = metrics.fold(0L) { total, id -> total + getMetric(id) }

    private fun gcStat(name: String): Long = Debug.getRuntimeStat(name)?.toLongOrNull() ?: 0L

    private val MAIN = intArrayOf(
        FrameMetrics.INPUT_HANDLING_DURATION,
        FrameMetrics.ANIMATION_DURATION,
        FrameMetrics.LAYOUT_MEASURE_DURATION,
        FrameMetrics.DRAW_DURATION,
    )
    private val RENDER = intArrayOf(
        FrameMetrics.SYNC_DURATION,
        FrameMetrics.COMMAND_ISSUE_DURATION,
        FrameMetrics.SWAP_BUFFERS_DURATION,
    )
}
