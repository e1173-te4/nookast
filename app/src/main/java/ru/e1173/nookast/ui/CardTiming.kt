package ru.e1173.nookast.ui

import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalView
import ru.e1173.nookast.diagnostics.ControlJournal

/**
 * The connection card's own times in the journal (BL-115): it lives in a popup window, which the
 * activity's frame listener does not see. Writes nothing while the journal is off.
 */
internal object CardTiming {
    private const val WATCH_MS = 3_000L

    /** How many times the card was opened in this process: the first one compiles shaders. */
    private var opened = 0

    /** When the close was asked for; 0 when it was not. */
    var closedAt = 0L

    /** Call inside the popup's content. [openedAt] is the tap, in uptime milliseconds. */
    @Composable
    fun Watch(journal: ControlJournal, activityView: View, openedAt: Long, playing: Boolean) {
        if (!journal.isRecording) return
        val popupView = LocalView.current
        LaunchedEffect(Unit) {
            val number = ++opened
            val state = if (playing) "playing" else "paused"
            popupView.afterNextFrame {
                journal.record(ControlJournal.Category.PERF, "card open=$number $state shown=${SystemClock.uptimeMillis() - openedAt}")
            }
            // The longest gap between frames: a stall of either thread shows up here.
            var previous = withFrameNanos { it }
            val until = SystemClock.uptimeMillis() + WATCH_MS
            var longest = 0L
            var slow = 0
            while (SystemClock.uptimeMillis() < until) {
                val now = withFrameNanos { it }
                val gap = (now - previous) / 1_000_000
                previous = now
                longest = maxOf(longest, gap)
                if (gap > 33) slow++
            }
            journal.record(ControlJournal.Category.PERF, "card open=$number $state gap max=$longest >33=$slow")
        }
        DisposableEffect(Unit) {
            // A close that nothing watched (recording was off) must not be reported by this one.
            closedAt = 0L
            onDispose {
                val asked = closedAt
                closedAt = 0L
                if (asked != 0L) {
                    activityView.afterNextFrame {
                        journal.record(ControlJournal.Category.PERF, "card closed=${SystemClock.uptimeMillis() - asked}")
                    }
                    activityView.invalidate()
                }
            }
        }
    }

    private fun View.afterNextFrame(block: () -> Unit) {
        // Before Android 10 there is no commit callback: the next animation frame is close enough.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            viewTreeObserver.registerFrameCommitCallback { post(block) }
            invalidate()
        } else {
            postOnAnimation(block)
        }
    }
}
