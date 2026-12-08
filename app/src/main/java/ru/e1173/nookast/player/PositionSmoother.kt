package ru.e1173.nookast.player

import kotlin.math.abs

/**
 * The position the screens show while an episode plays (user, 7.12.2026: on an episode without
 * chapters the thumb stepped a little forward and back). The MediaController does not read the
 * player: it extrapolates from the session's last report by the clock, and every new report (about
 * every few seconds, and on each event) corrects that estimate, often backwards by a fraction of a
 * second. Shown raw, each correction is a step back.
 *
 * While it plays the shown position follows the clock at the playback speed and leans halfway
 * towards the controller's figure on each tick, so the steps stay even and its lead over a stalled
 * player stays within about one tick; it never moves back. A gap wider than [RESYNC_MS] is a jump
 * (a seek, a stall, another item) and is taken as it is, as is any position while paused. [reset]
 * forgets the history: on a seek, a discontinuity or a new item.
 */
internal class PositionSmoother {
    private var mediaId: String? = null
    private var shownMs = 0L
    private var atElapsedMs = 0L
    private var tracking = false

    fun reset() {
        tracking = false
    }

    fun next(mediaId: String?, rawMs: Long, playing: Boolean, speed: Float, nowElapsedMs: Long): Long {
        val raw = rawMs.coerceAtLeast(0)
        if (!tracking || mediaId != this.mediaId || !playing) return accept(mediaId, raw, playing, nowElapsedMs)
        val elapsed = (nowElapsedMs - atElapsedMs).coerceAtLeast(0)
        val expected = shownMs + (elapsed * speed.coerceAtLeast(0f)).toLong()
        val error = raw - expected
        if (abs(error) > RESYNC_MS) return accept(mediaId, raw, true, nowElapsedMs)
        val shown = maxOf(shownMs, expected + error / 2)
        shownMs = shown
        atElapsedMs = nowElapsedMs
        return shown
    }

    private fun accept(mediaId: String?, raw: Long, playing: Boolean, nowElapsedMs: Long): Long {
        this.mediaId = mediaId
        shownMs = raw
        atElapsedMs = nowElapsedMs
        tracking = playing
        return raw
    }

    companion object {
        /** Wider than any estimate correction, narrower than the shortest seek step (5 s). */
        const val RESYNC_MS = 2_000L
    }
}
