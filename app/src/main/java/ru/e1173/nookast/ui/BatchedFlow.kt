package ru.e1173.nookast.ui

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/**
 * A catalog refresh writes one podcast after another, and every write hands the screen the whole
 * list again (BL-102). The first value after a quiet time passes at once; those that follow within
 * [windowMs] become one, the latest, at the window's end. A value [urgent] against the one shown —
 * something the listener did — does not wait.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun <T : Any> Flow<T>.batched(windowMs: Long, urgent: (shown: T, next: T) -> Boolean): Flow<T> = flow {
    coroutineScope {
        val source = produce { collect { send(it) } }
        var shown: T? = null
        var held: T? = null
        var window: Job? = null
        var open = true

        suspend fun show(value: T) {
            window?.cancel()
            held = null
            shown = value
            emit(value)
            window = launch { delay(windowMs) }
        }

        while (open) {
            select {
                source.onReceiveCatching { result ->
                    val next = result.getOrNull()
                    val last = shown
                    when {
                        next == null -> {
                            result.exceptionOrNull()?.let { throw it }
                            open = false
                        }
                        last == null || window?.isActive != true || urgent(last, next) -> show(next)
                        else -> held = next
                    }
                }
                // Only while something waits: a finished window would otherwise be selected again and again.
                window?.takeIf { held != null }?.onJoin?.invoke { held?.let { show(it) } }
            }
        }
        held?.let { emit(it) }
        window?.cancel()
    }
}
