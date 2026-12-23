package ru.e1173.nookast.player

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.core.content.edit
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.core.sync.AccountIdentity
import ru.e1173.nookast.core.sync.SyncCallException
import ru.e1173.nookast.core.sync.SyncFailure
import java.util.concurrent.ConcurrentHashMap

/** How much of every episode of a podcast is left out: its intro and its ending, in whole seconds. */
data class PodcastSkip(val startSeconds: Int = 0, val endSeconds: Int = 0) {
    fun normalized() = PodcastSkip(startSeconds.coerceIn(0, MAX_SECONDS), endSeconds.coerceIn(0, MAX_SECONDS))

    companion object {
        /** Only a guard against nonsense: an episode the skips would swallow plays whole anyway. */
        const val MAX_SECONDS = 3_600
    }
}

/** A short episode keeps at least this much between its two skips, otherwise they do not apply to it. */
internal const val SKIP_MIN_LEFT_MS = 60_000L

private fun PodcastSkip.fits(durationMs: Long): Boolean =
    durationMs > 0 && durationMs - (startSeconds + endSeconds) * 1_000L >= SKIP_MIN_LEFT_MS

/**
 * Where playback starts: never inside the skipped intro, as the PinePods web player does (`audio.rs`, 0.9.2).
 * Without a known length nothing is skipped: a start past the end of a trailer would finish it unheard.
 */
internal fun PodcastSkip.startPosition(resumeMs: Long, durationMs: Long?): Long =
    if (startSeconds > 0 && durationMs != null && fits(durationMs)) maxOf(resumeMs, startSeconds * 1_000L) else resumeMs

/** Where the skipped ending begins, or null while there is nothing to skip. */
internal fun PodcastSkip.endPosition(durationMs: Long?): Long? =
    if (endSeconds > 0 && durationMs != null && fits(durationMs)) durationMs - endSeconds * 1_000L else null

/**
 * The skips of each podcast (DEC-083): PinePods keeps them, this is the copy the player reads, so they work
 * offline. Kept in `playback_preferences` beside the other playback settings, keyed by the account.
 * A choice made here stays [pending] until the server took it, and no server answer replaces it before that.
 * A choice the server kept refusing stays too, as [refused].
 */
class PodcastSkipStore(private val preferences: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(NAME, Context.MODE_PRIVATE))

    fun get(account: String, podcastId: Int): PodcastSkip = PodcastSkip(
        preferences.getInt(key(account, podcastId, START), 0),
        preferences.getInt(key(account, podcastId, END), 0),
    ).normalized()

    /** Counts the choices: an answer asked for before the latest one is older than it. */
    @Volatile
    var choices = 0
        private set

    /** The listener's choice: applies at once and waits for the server. */
    @Synchronized
    fun choose(account: String, podcastId: Int, skip: PodcastSkip) {
        choices++
        preferences.edit {
            write(account, podcastId, skip.normalized())
            putBoolean(key(account, podcastId, PENDING), true)
            remove(key(account, podcastId, REFUSED))
        }
        version++
    }

    /** The server's value, asked for when [choices] was [asked]; ignored while a choice made here has not reached it. */
    @Synchronized
    fun adopt(account: String, podcastId: Int, skip: PodcastSkip, asked: Int) {
        if (asked != choices || isPending(account, podcastId) || refused(account, podcastId)) return
        if (get(account, podcastId) != skip.normalized()) {
            preferences.edit { write(account, podcastId, skip.normalized()) }
            version++
        }
    }

    /** The server took [sent]; a newer choice made meanwhile keeps waiting. */
    @Synchronized
    fun confirm(account: String, podcastId: Int, sent: PodcastSkip) {
        if (get(account, podcastId) == sent) preferences.edit { remove(key(account, podcastId, PENDING)) }
    }

    /** The server kept refusing [sent]: it stays on this device and is no longer sent by itself. */
    @Synchronized
    fun refuse(account: String, podcastId: Int, sent: PodcastSkip) {
        if (get(account, podcastId) != sent) return
        preferences.edit {
            remove(key(account, podcastId, PENDING))
            putBoolean(key(account, podcastId, REFUSED), true)
        }
    }

    /** The server answers about this podcast again: a refused choice is worth sending once more. */
    @Synchronized
    fun retryRefused(account: String, podcastId: Int) {
        if (!refused(account, podcastId)) return
        preferences.edit {
            remove(key(account, podcastId, REFUSED))
            putBoolean(key(account, podcastId, PENDING), true)
        }
    }

    fun isPending(account: String, podcastId: Int): Boolean = preferences.getBoolean(key(account, podcastId, PENDING), false)

    fun refused(account: String, podcastId: Int): Boolean = preferences.getBoolean(key(account, podcastId, REFUSED), false)

    /** Podcasts whose choice has not reached the server yet. */
    fun pending(account: String): List<Int> = preferences.all.keys.mapNotNull { key ->
        key.takeIf { it.startsWith("$PREFIX$account.") && it.endsWith(PENDING) }
            ?.removePrefix("$PREFIX$account.")?.removeSuffix(PENDING)?.toIntOrNull()
    }.sorted()

    /** Moves on with every stored skip, so a reader may keep what it read until then. */
    @Volatile
    var version = 0
        private set

    private fun SharedPreferences.Editor.write(account: String, podcastId: Int, skip: PodcastSkip) {
        putOrRemove(key(account, podcastId, START), skip.startSeconds)
        putOrRemove(key(account, podcastId, END), skip.endSeconds)
    }

    private fun SharedPreferences.Editor.putOrRemove(key: String, value: Int) {
        if (value > 0) putInt(key, value) else remove(key)
    }

    private fun key(account: String, podcastId: Int, kind: String) = "$PREFIX$account.$podcastId$kind"

    companion object {
        const val NAME = "playback_preferences"
        private const val PREFIX = "podcast_skip."
        private const val START = ".start"
        private const val END = ".end"
        private const val PENDING = ".pending"
        private const val REFUSED = ".refused"

        /** Whether a changed preference [key] belongs to a podcast's skips. */
        fun owns(key: String?): Boolean = key == null || key.startsWith(PREFIX)
    }
}

/** The two server calls of the skips; [ru.e1173.nookast.core.sync.PinePodsSyncApi] makes them. */
interface PodcastSkipApi {
    fun podcastSkip(session: AuthSession, podcastId: Int): PodcastSkip

    fun setPodcastSkip(session: AuthSession, podcastId: Int, skip: PodcastSkip)
}

/** Carries the skips between [store] and the server. Blocking: call on IO. */
class PodcastSkipSync(
    private val store: PodcastSkipStore,
    private val api: PodcastSkipApi,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Refusals(val count: Int, val againAtMs: Long)

    private val refusals = ConcurrentHashMap<Pair<String, Int>, Refusals>()

    /**
     * Sends what waits. A failure of the connection keeps everything for the next pass. A refusal concerns one
     * podcast: a proxy answers 404 while the server restarts, so it is asked again later and later, and only
     * after [MAX_REFUSALS] the choice stays on this device alone.
     */
    @Synchronized
    fun deliver(session: AuthSession) {
        val account = AccountIdentity.of(session).fingerprint
        for (podcastId in store.pending(account)) {
            val key = account to podcastId
            val earlier = refusals[key]
            if (earlier != null && now() < earlier.againAtMs) continue
            val skip = store.get(account, podcastId)
            try {
                api.setPodcastSkip(session, podcastId, skip)
                refusals.remove(key)
                store.confirm(account, podcastId, skip)
            } catch (error: SyncCallException) {
                if (error.failure != SyncFailure.PERMANENT && error.failure != SyncFailure.PROTOCOL) return
                val count = (earlier?.count ?: 0) + 1
                if (count < MAX_REFUSALS) {
                    refusals[key] = Refusals(count, now() + REFUSAL_PAUSE_MS * count)
                } else {
                    refusals.remove(key)
                    store.refuse(account, podcastId, skip)
                }
            }
        }
    }

    /** Reads the server's value for one podcast; failures leave the local copy as it is. */
    fun refresh(session: AuthSession, podcastId: Int) {
        val account = AccountIdentity.of(session).fingerprint
        if (store.isPending(account, podcastId)) return
        val asked = store.choices
        val server = try {
            api.podcastSkip(session, podcastId)
        } catch (_: SyncCallException) {
            return
        }
        store.adopt(account, podcastId, server, asked)
        store.retryRefused(account, podcastId)
    }

    fun hasPending(session: AuthSession): Boolean = store.pending(AccountIdentity.of(session).fingerprint).isNotEmpty()

    private companion object {
        const val MAX_REFUSALS = 3
        const val REFUSAL_PAUSE_MS = 5 * 60_000L
    }
}

/** The furthest the card's steps go; a longer value set in the web app stays until it is changed here. */
internal const val SKIP_STEP_MAX_SECONDS = 600

private const val SKIP_STEP_SECONDS = 5
private const val SKIP_HELD_STEP_SECONDS = 15
private const val SKIP_HELD_FROM_SECONDS = 60

/** The next value of a skip: five seconds a tap, a quarter of a minute while held past the first minute. */
internal fun nextSkip(seconds: Int, up: Boolean, held: Boolean): Int {
    val step = if (held && seconds >= SKIP_HELD_FROM_SECONDS) SKIP_HELD_STEP_SECONDS else SKIP_STEP_SECONDS
    // Off the grid (37 s from the web app) the first step lands on it.
    val next = if (up) (seconds / step + 1) * step else (seconds - 1).floorDiv(step) * step
    return if (up) next.coerceAtMost(maxOf(SKIP_STEP_MAX_SECONDS, seconds)) else next.coerceAtLeast(0)
}
