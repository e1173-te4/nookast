package ru.e1173.nookast.player

import androidx.media3.common.Player
import kotlin.math.abs

/** What to do with the server position read right after an episode started (SYNC.md §5.10). */
internal sealed interface StartReadAction {
    data object None : StartReadAction

    /**
     * Within the start window: continue from the server position, offering to go back.
     * [serverMs] is the server's place; [toMs] is earlier after a long break (§5.10a).
     */
    data class Jump(val toMs: Long, val fromMs: Long, val serverMs: Long = toMs) : StartReadAction

    /** After the window: leave playback alone and offer the server position. */
    data class Offer(val toMs: Long) : StartReadAction

    /** The own place after a break of more than a day: go on [byMs] earlier (§5.10a). */
    data class Rewind(val toMs: Long, val byMs: Long) : StartReadAction
}

/**
 * Decides on a control read (§5.10). [startPositionMs] is where playback started; the read
 * answered [elapsedSinceStartMs] later with [serverPositionMs]. A local intent that was still
 * undelivered when playback started is newer than the server ([localPendingAtStart]), so nothing
 * happens then. A difference within [TOLERANCE_MS] is noise.
 */
internal fun decideStartRead(
    startPositionMs: Long,
    serverPositionMs: Long,
    serverCompleted: Boolean,
    localPendingAtStart: Boolean,
    elapsedSinceStartMs: Long,
    durationMs: Long?,
    /**
     * Playback resumed on this device after its own pause (a call, a stop at the lights): it was
     * listening here last, so the server answer can only be offered, never jumped to (user,
     * 9.11.2026: after a call Play jumped back to a mark an hour old from the computer, the car's
     * newer position had not reached the server yet).
     */
    resumedHere: Boolean = false,
    /** The place this device itself left by its rewind (§5.10a): there the server is not ahead of it. */
    rewoundFromMs: Long? = null,
): StartReadAction {
    if (localPendingAtStart || serverCompleted) return StartReadAction.None
    if (serverPositionMs <= 0) return StartReadAction.None
    if (durationMs != null && durationMs > 0 && serverPositionMs >= durationMs) return StartReadAction.None
    if (abs(serverPositionMs - startPositionMs) <= TOLERANCE_MS) return StartReadAction.None
    if (rewoundFromMs != null && startPositionMs < rewoundFromMs && abs(serverPositionMs - rewoundFromMs) <= TOLERANCE_MS) {
        return StartReadAction.None
    }
    return if (elapsedSinceStartMs <= START_WINDOW_MS && !resumedHere) {
        StartReadAction.Jump(toMs = serverPositionMs, fromMs = startPositionMs + elapsedSinceStartMs)
    } else {
        StartReadAction.Offer(serverPositionMs)
    }
}

/**
 * The listener chose a place while the read was under way: that place is newer than the server's, so nothing moves
 * the player any more, and the other device's place is only offered (S114).
 */
internal fun afterPlaceChosen(decided: StartReadAction): StartReadAction = when (decided) {
    is StartReadAction.Jump -> StartReadAction.Offer(decided.serverMs)
    is StartReadAction.Rewind -> StartReadAction.None
    else -> decided
}

/**
 * The player moved the same episode to another source itself (a failed host, a finished download). That is no new
 * start: what was heard may not have reached the server yet, and a control read would take its old place (S115).
 */
internal fun isOwnSourceSwitch(switchingToUrl: String?, previousId: String?, id: String?, url: String?, reason: Int): Boolean =
    switchingToUrl != null && url == switchingToUrl && previousId == id && reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED

internal const val START_WINDOW_MS = 10_000L
internal const val TOLERANCE_MS = 15_000L

/** Reads that take longer than this are abandoned (§5.10). */
internal const val CONTROL_READ_TIMEOUT_MS = 60_000L
