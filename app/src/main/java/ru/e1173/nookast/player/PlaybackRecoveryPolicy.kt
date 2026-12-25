package ru.e1173.nookast.player

internal fun nextRecoverySource(
    currentUrl: String?,
    primaryUrl: String?,
    fallbackUrl: String?,
    attemptedUrls: Set<String>,
): String? = listOfNotNull(primaryUrl, fallbackUrl)
    .map(String::trim)
    .filter(String::isNotEmpty)
    .distinct()
    .firstOrNull { it != currentUrl && it !in attemptedUrls }

internal fun recoveryRetryDelayMs(attempt: Int): Long {
    val exponent = attempt.coerceIn(0, 5)
    return (2_000L shl exponent).coerceAtMost(60_000L)
}

/**
 * What a playback error means for recovery (plan 4.6). Only a transient one is retried with
 * back-off; a missing file, a refused request or an unplayable format would fail the same way
 * every time, so the player stops at once and says why.
 */
internal enum class PlaybackErrorKind { TRANSIENT, MISSING, REFUSED, UNSUPPORTED }

internal fun playbackErrorKind(errorCode: Int, httpStatus: Int? = null): PlaybackErrorKind = when {
    httpStatus == 404 || httpStatus == 410 -> PlaybackErrorKind.MISSING
    httpStatus == 401 || httpStatus == 403 -> PlaybackErrorKind.REFUSED
    httpStatus != null && httpStatus in 400..499 && httpStatus != 408 && httpStatus != 429 -> PlaybackErrorKind.REFUSED
    httpStatus != null -> PlaybackErrorKind.TRANSIENT
    errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> PlaybackErrorKind.MISSING
    errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_NO_PERMISSION ||
        errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> PlaybackErrorKind.REFUSED
    errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE ||
        errorCode in PARSING_ERRORS || errorCode in DECODING_ERRORS -> PlaybackErrorKind.UNSUPPORTED
    else -> PlaybackErrorKind.TRANSIENT
}

/**
 * A skip while the old episode waited for its retry: the player stays failed in IDLE, the retry of the old
 * episode is cancelled, and nobody else would load the new one.
 */
internal fun androidx.media3.common.Player.loadAfterFailedItem() {
    if (currentMediaItem != null && playWhenReady && playbackState == androidx.media3.common.Player.STATE_IDLE && playerError != null) prepare()
}

/**
 * Without internet any failure of a remote source is retried (DEC-081): a captive portal answers with
 * its own page (a parsing error), a router may refuse with 403 or 404. Those say nothing of the episode.
 */
internal fun offlineAwareErrorKind(kind: PlaybackErrorKind, remote: Boolean, networkValidated: Boolean): PlaybackErrorKind =
    if (remote && !networkValidated) PlaybackErrorKind.TRANSIENT else kind

// Media3 groups its codes by thousands: 3xxx parsing, 4xxx decoding.
private val PARSING_ERRORS = 3000..3999
private val DECODING_ERRORS = 4000..4999

/** How long a start may wait without a validated network before the player says «no connection» (DEC-081). */
internal const val NO_CONNECTION_AFTER_MS = 30_000L

/** Attempts on a network that reaches the internet before the player stops (P-10, about four minutes). */
internal const val MAX_RECOVERY_ATTEMPTS = 8

/** Without internet the retries go on in the background this long, then the player stops (DEC-081, P-10). */
internal const val OFFLINE_RETRY_LIMIT_MS = 30L * 60 * 1_000

/**
 * Whether the player shows «no connection» instead of the endless spinner: it has waited for sound
 * since [waitingSinceMs] (0 while nothing waits) for [NO_CONNECTION_AFTER_MS] and the network does
 * not reach the internet. A slow host on a working network is the source pill's business, not this.
 */
internal fun noConnectionShown(waitingSinceMs: Long, nowMs: Long, networkValidated: Boolean): Boolean =
    waitingSinceMs > 0 && !networkValidated && nowMs - waitingSinceMs >= NO_CONNECTION_AFTER_MS

/**
 * Whether the recovery stops after [attempt] failed tries. On a network without internet nothing
 * says the source is bad, so the tries go on (the sound comes back by itself when the internet
 * does, DEC-081) for [OFFLINE_RETRY_LIMIT_MS]; on a working network [MAX_RECOVERY_ATTEMPTS] is enough.
 */
internal fun recoveryGivesUp(attempt: Int, networkValidated: Boolean, waitingMs: Long): Boolean =
    if (networkValidated) attempt >= MAX_RECOVERY_ATTEMPTS else waitingMs >= OFFLINE_RETRY_LIMIT_MS

/**
 * Whether a change of the network's capabilities retries the waiting source at once: Wi-Fi that
 * gets its internet back stays the same network, so no `onAvailable` comes, only VALIDATED. The first
 * report after registration ([wasValidated] null) only tells what the network is.
 */
internal fun retriesOnValidation(wasValidated: Boolean?, nowValidated: Boolean): Boolean =
    wasValidated == false && nowValidated

/**
 * Whether the main button shows Pause: the sound plays, loads, or waits for the next retry of a failed
 * remote source (the player sits in IDLE with its error between the tries; IDLE without one is a stop). Until 1.2.7 that wait showed Play, so offline
 * the button flickered between the two while the line under it promised to resume by itself (BL-029).
 */
internal fun playbackIntended(isPlaying: Boolean, playWhenReady: Boolean, state: Int, remote: Boolean, failed: Boolean): Boolean =
    isPlaying || (
        playWhenReady && (
            state == androidx.media3.common.Player.STATE_BUFFERING ||
                (state == androidx.media3.common.Player.STATE_IDLE && remote && failed)
            )
        )

/**
 * The error to show: only once the player has stopped trying (the service retries remote sources only).
 * Play is the way to try again then (BL-029), and the text stays until Play, not just until the next
 * player event. Without internet a remote source says nothing of the episode ([offlineAwareErrorKind]).
 */
internal fun stoppedError(errorCode: Int?, playWhenReady: Boolean, remote: Boolean, kind: PlaybackErrorKind? = null, networkValidated: () -> Boolean): PlaybackError? {
    if (errorCode == null || (playWhenReady && remote)) return null
    if (remote && !networkValidated()) return PlaybackError.NO_CONNECTION
    // The status does not cross the session, only the service's [kind] of it: a missing file has its own words.
    if (kind == PlaybackErrorKind.MISSING) return PlaybackError.SOURCE_MISSING
    // A server that answered with another error did refuse, and a promise
    // that Play helps would be empty for a deleted episode.
    if (errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) return PlaybackError.SOURCE_REFUSED
    return playbackErrorKind(errorCode).shownError()
}

internal fun PlaybackErrorKind.shownError(): PlaybackError = when (this) {
    PlaybackErrorKind.MISSING -> PlaybackError.SOURCE_MISSING
    PlaybackErrorKind.REFUSED -> PlaybackError.SOURCE_REFUSED
    PlaybackErrorKind.UNSUPPORTED -> PlaybackError.UNSUPPORTED
    PlaybackErrorKind.TRANSIENT -> PlaybackError.PLAYBACK
}
