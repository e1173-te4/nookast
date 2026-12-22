package ru.e1173.nookast.core.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import ru.e1173.nookast.core.errors.bestEffort

/**
 * Where synchronization errors that no one else sees are written down (docs/SYNC.md §8.2).
 *
 * A line holds the place and the kind of the error, never its message: a message may quote the
 * server, an address with its key or a title. The journal is opt-in, so the last error of the app
 * itself is also kept in [latestInternal] for the device report.
 */
class SyncErrorLog(
    private val wallTimeMs: () -> Long = System::currentTimeMillis,
    private val journal: (String) -> Unit = {},
) {
    /** The last error that came from the app or its database, not from the server or the network. */
    @Volatile
    var latestInternal: String? = null
        private set

    @Volatile
    var latestInternalAtMs: Long = 0
        private set

    private val written = HashMap<String, Pair<String, Long>>()

    fun record(place: String, error: Throwable) {
        val line = describe(place, error)
        if (error !is SyncCallException) {
            latestInternal = line
            latestInternalAtMs = wallTimeMs()
        }
        write(place, line)
    }

    /** A failure of the outside world, such as an unreachable podcast host: no error of the app. */
    fun recordExpected(place: String, error: Throwable) = write(place, describe(place, error, EXPECTED))

    private fun write(place: String, line: String) {
        if (isRepeat(place, line)) return
        // Writing down an error must never become a second one.
        bestEffort { journal(line) }
    }

    /** Offline every pass fails the same way a few times a minute; that would push the controls out of the journal. */
    private fun isRepeat(place: String, line: String): Boolean = synchronized(written) {
        val now = wallTimeMs()
        val last = written[place]
        if (last != null && last.first == line && now - last.second in 0 until REPEAT_AFTER_MS) return true
        written[place] = line to now
        false
    }

    companion object {
        private const val REPEAT_AFTER_MS = 10 * 60_000L
        private const val MAX_CAUSES = 4

        private const val EXPECTED = "EXPECTED"

        fun describe(place: String, error: Throwable, otherwise: String = SyncFailure.INTERNAL.name): String = buildString {
            append("place=").append(place)
            if (error is SyncCallException) {
                append(" failure=").append(error.failure.name).append(" http=").append(error.httpCode ?: "-")
            } else {
                append(" failure=").append(otherwise)
            }
            val chain = generateSequence(error) { it.cause?.takeIf { next -> next !== it } }.take(MAX_CAUSES)
            append(" error=").append(chain.joinToString(">") { it.javaClass.simpleName })
        }
    }
}

/**
 * Runs [block]; an error goes to [onError] and the result is null. Cancellation of the caller is
 * passed on. A cancellation that is not the caller's own (a closed database throws one) is an error
 * like any other, so it cannot quietly end a loop.
 */
internal suspend fun <T> reporting(place: String, onError: (String, Throwable) -> Unit, block: suspend () -> T): T? =
    try {
        block()
    } catch (error: Throwable) {
        if (error is CancellationException) currentCoroutineContext().ensureActive()
        onError(place, error)
        null
    }
