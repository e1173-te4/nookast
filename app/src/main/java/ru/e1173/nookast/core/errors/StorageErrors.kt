package ru.e1173.nookast.core.errors

import android.database.SQLException
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.retryWhen

/**
 * The phone's storage failed: the database refused a statement or the disk is full or unreadable.
 * Playback and the screens can go on after it. Anything else that escapes a coroutine is a bug.
 */
fun isStorageError(error: Throwable): Boolean =
    generateSequence(error) { it.cause?.takeIf { next -> next !== it } }
        .take(MAX_CAUSES)
        .any { it is SQLException || it is IOException }

private const val MAX_CAUSES = 8

/**
 * A database query a screen lives on. A coroutine that collects it ends with the first error, and the
 * screen would show old data until the app restarts: after a storage error the query runs again.
 */
fun <T> Flow<T>.survivingStorageErrors(record: (String, Throwable) -> Unit, place: String): Flow<T> =
    retryWhen { error, _ ->
        isStorageError(error).also { again ->
            if (again) {
                record(place, error)
                delay(QUERY_AGAIN_MS)
            }
        }
    }

internal const val QUERY_AGAIN_MS = 5_000L

/**
 * Coroutine handlers for the scopes of the player, the screens and the start of the app (S-15,
 * BL-055). A storage error is written down and survived, never dropped in silence. A bug still goes
 * to the default handler, so it leaves a crash report.
 */
class StorageErrors(
    private val record: (String, Throwable) -> Unit,
    /** Tells the user that the last action may be lost. */
    private val notifyLostAction: () -> Unit = {},
    private val crash: (Throwable) -> Unit = { error ->
        val thread = Thread.currentThread()
        thread.uncaughtExceptionHandler?.uncaughtException(thread, error)
    },
    private val elapsedMs: () -> Long = android.os.SystemClock::elapsedRealtime,
) {
    private val lastNoticeMs = AtomicLong(Long.MIN_VALUE)

    /** Background work: the error goes to the journal and the device report. */
    fun handler(place: String): CoroutineExceptionHandler = Handler { error -> handle(place, error) }

    /** Work the user asked for on a screen: they are told as well, not more than once in [NOTICE_EVERY_MS]. */
    fun actionHandler(place: String): CoroutineExceptionHandler = Handler { error ->
        if (handle(place, error)) {
            val now = elapsedMs()
            val last = lastNoticeMs.get()
            if ((last == Long.MIN_VALUE || now - last >= NOTICE_EVERY_MS) && lastNoticeMs.compareAndSet(last, now)) {
                notifyLostAction()
            }
        }
    }

    private fun handle(place: String, error: Throwable): Boolean {
        if (!isStorageError(error)) {
            crash(error)
            return false
        }
        record(place, error)
        return true
    }

    private class Handler(private val onError: (Throwable) -> Unit) :
        kotlin.coroutines.AbstractCoroutineContextElement(CoroutineExceptionHandler),
        CoroutineExceptionHandler {
        override fun handleException(context: CoroutineContext, exception: Throwable) = onError(exception)
    }

    companion object {
        const val NOTICE_EVERY_MS = 10_000L
    }
}
