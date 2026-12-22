package ru.e1173.nookast.core.errors

/**
 * Runs [block] and goes on whatever it threw: for a step whose failure changes nothing for the user,
 * such as unregistering a callback twice or a diagnostic line. It says so by its name; `runCatching`
 * is for a result somebody reads (BL-044). A cancellation is swallowed as well: the coroutine ends at
 * its next suspension point.
 */
internal inline fun bestEffort(block: () -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
        // Named after this: nobody needs the error.
    }
}
