package ru.e1173.nookast.player

import android.content.SharedPreferences
import androidx.core.content.edit
import ru.e1173.nookast.core.sync.ListenedRow
import ru.e1173.nookast.core.sync.ObservedAt
import ru.e1173.nookast.core.sync.SyncClock
import kotlin.math.abs

/** A pause longer than this is a break: the episode goes on a little earlier (BL-120, SYNC.md §5.10a). */
internal const val BREAK_MS = 24 * 3_600_000L

/** How long a start that may need the rewind waits for the server before this device decides alone. */
internal const val REWIND_WAIT_MS = 3_000L

/** Less than this is not worth a jump and a message. */
private const val MIN_REWIND_MS = 5_000L

/** The largest rewind on offer: playback may have stopped inside the part it went back over. */
private const val MAX_REWIND_MS = 120_000L

/** What is known about a start when the rewind is decided; null = unknown. */
internal data class BreakStart(
    val startMs: Long,
    /** The place this device remembers. */
    val localPlaceMs: Long?,
    val serverPlaceMs: Long?,
    /** How long ago the episode was heard, on this device and by the server's history. */
    val localAgeMs: Long?,
    val serverAgeMs: Long?,
    /** The setting; 0 = do not rewind. */
    val rewindMs: Long,
    /** The end of the part gone back over last time, when playback stopped inside it. */
    val leftByRewindMs: Long? = null,
    /** Where the podcast's skipped intro ends. */
    val introEndMs: Long = 0,
)

/**
 * Adds the rewind after a long break to the control read's [action], so that there is one jump and one
 * message. The place is settled first: another device's place is stepped back from only when the server
 * says it was heard there long ago, and a place the listener picked is played as picked.
 */
internal fun rewindAfterBreak(action: StartReadAction, start: BreakStart, chapterStartsMs: List<Long> = emptyList()): StartReadAction {
    val ageMs = listOfNotNull(start.localAgeMs, start.serverAgeMs).minOrNull() ?: return action
    if (start.rewindMs <= 0 || ageMs <= BREAK_MS) return action
    fun target(baseMs: Long): Long? = maxOf(
        baseMs - start.rewindMs,
        start.introEndMs,
        chapterStartsMs.filter { it <= baseMs }.maxOrNull() ?: 0L,
        0L,
    ).takeIf { baseMs - it >= MIN_REWIND_MS }
    return when (action) {
        is StartReadAction.Jump -> {
            if (start.serverAgeMs == null) return action
            target(action.serverMs)?.let { action.copy(toMs = it) } ?: action
        }
        StartReadAction.None -> {
            if (!start.isRememberedPlace()) return action
            target(start.startMs)?.let { StartReadAction.Rewind(toMs = it, byMs = start.startMs - it) } ?: action
        }
        else -> action
    }
}

private fun BreakStart.isRememberedPlace(): Boolean {
    if (listOfNotNull(localPlaceMs, serverPlaceMs).any { abs(startMs - it) <= TOLERANCE_MS }) return true
    return leftByRewindMs != null && startMs in leftByRewindMs - MAX_REWIND_MS - TOLERANCE_MS..leftByRewindMs
}

/**
 * The place a rewind from [fromMs] leaves behind: no less than the progress row ([rowMs], which has taken
 * the server's answer) and an [earlierMs] rewind's place that playback never came back to. Below it a
 * step forward, "Go back" included, is not recorded ([isSeekIntent]).
 */
internal fun placeLeft(fromMs: Long, earlierMs: Long?, rowMs: Long?): Long =
    listOfNotNull(earlierMs, rowMs).filter { it in fromMs..fromMs + MAX_REWIND_MS + TOLERANCE_MS }.maxOrNull() ?: fromMs

/**
 * How long ago the server's history (newest first) says the episode was heard. One that is not on the
 * page was heard before its oldest row, which answers the question only when that row is old itself.
 */
internal fun serverAgeMs(rows: List<ListenedRow>, episodeIds: Set<Int>, nowEpochMs: Long): Long? {
    val listed = rows.filter { it.episodeId in episodeIds }.maxOfOrNull { it.listenedAtEpochMs }
    if (listed != null) return (nowEpochMs - listed).coerceAtLeast(0)
    return rows.minOfOrNull { it.listenedAtEpochMs }?.let { nowEpochMs - it }?.takeIf { it > BREAK_MS }
}

/**
 * Whether a seek is the listener's choice of a place for every device. Inside the part the app went back
 * over ([rewoundFromMs] is its end) a step forward is only skipping what was already heard: recorded, it
 * would take the other devices back.
 */
internal fun isSeekIntent(fromMs: Long, toMs: Long, rewoundFromMs: Long?): Boolean =
    rewoundFromMs == null || toMs < fromMs || toMs >= rewoundFromMs

/**
 * When each episode was last heard on this device. Progress rows cannot tell: going over a heard part
 * again writes nothing to them. Kept on this device only; no mark means unknown, not long ago.
 */
internal class LastHeardStore(private val preferences: SharedPreferences, private val clock: SyncClock) {
    private data class Mark(val at: ObservedAt, val rewoundFromMs: Long?, val placeMs: Long?) {
        /** Only marks made here know this device's uptime. */
        val elsewhere get() = at.elapsedMs == null
    }

    fun mark(account: String, episodeId: Int, rewoundFromMs: Long? = null, placeMs: Long? = null) =
        write(account, episodeId, ObservedAt(clock.wallTimeMs(), clock.elapsedRealtimeMs(), clock.bootCount()), rewoundFromMs, placeMs)

    /** The app took the place of another device, heard there at [heardAtEpochMs]. */
    fun markHeardElsewhere(account: String, episodeId: Int, heardAtEpochMs: Long) =
        write(account, episodeId, ObservedAt(heardAtEpochMs), null, null)

    private fun write(account: String, episodeId: Int, at: ObservedAt, rewoundFromMs: Long?, placeMs: Long?) {
        val value = listOf(at.wallMs, at.elapsedMs, at.boot, rewoundFromMs, placeMs).joinToString("|") { it?.toString().orEmpty() }
        preferences.edit { putString(key(account, episodeId), value) }
        val all = preferences.all
        if (all.size <= KEPT + SPARE) return
        val old = all.entries.sortedByDescending { parse(it.value)?.at?.wallMs ?: 0L }.drop(KEPT)
        preferences.edit { old.forEach { remove(it.key) } }
    }

    /**
     * The time since the newest of the mark and [touched], the time of the episode's progress row. Taking
     * another device's place writes that row too, so then only the mark counts.
     */
    fun ageMs(account: String, episodeId: Int, touched: ObservedAt? = null): Long? {
        val mark = read(account, episodeId)
        return listOfNotNull(mark?.at, touched.takeIf { mark?.elsewhere != true }).minOfOrNull { it.ageMs(clock) }
    }

    /** Where it was then: RSS-only episodes have no progress row to ask. */
    fun placeMs(account: String, episodeId: Int): Long? = read(account, episodeId)?.placeMs

    /** The place the last rewind left, while playback has not come back to it. */
    fun rewoundFromMs(account: String, episodeId: Int): Long? = read(account, episodeId)?.rewoundFromMs

    private fun read(account: String, episodeId: Int): Mark? = parse(preferences.all[key(account, episodeId)])

    private fun parse(value: Any?): Mark? {
        val parts = (value as? String)?.split('|')?.takeIf { it.size == 5 } ?: return null
        val at = ObservedAt(parts[0].toLongOrNull() ?: return null, parts[1].toLongOrNull(), parts[2].toIntOrNull())
        return Mark(at, parts[3].toLongOrNull(), parts[4].toLongOrNull())
    }

    private fun key(account: String, episodeId: Int) = "$account.$episodeId"

    companion object {
        const val NAME = "last_heard"
        const val KEPT = 500
        const val SPARE = 50
    }
}
