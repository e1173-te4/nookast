package ru.e1173.nookast.core.sync

import android.os.SystemClock
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.random.Random
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.data.local.EpisodeLabelEntity
import ru.e1173.nookast.data.local.HiddenLabelEntity

/** The key of a failed queue read in [SyncReport.failures]; no intent waits for it. */
internal const val QUEUE_READ = "queue read"

/** Outcome of one synchronization pass. */
data class SyncReport(
    val deliveredProgress: Int = 0,
    val deliveredQueue: Boolean = false,
    /** Set when the pass stopped on a failure that concerns the whole account (AUTH). */
    val stoppedBy: SyncFailure? = null,
    val failures: Map<String, SyncFailure> = emptyMap(),
    /** The database holds another account's data: nothing was pulled or sent (§10.3). */
    val quarantined: Boolean = false,
    /** Something undelivered was left for later by its backoff or pause, so this is not a clean pass. */
    val held: Boolean = false,
) {
    /** Why the server did not hand over the queue, which every pass asks for (BL-059). */
    val queueFailure: SyncFailure? get() = failures[QUEUE_READ]

    /** Without the label list: only the marks of other devices come later, so it is no trouble of the pass. */
    val troubles: Map<String, SyncFailure> get() = failures - HIDDEN_READ
}

/**
 * Delivery core of the synchronization redesign (docs/SYNC.md §5, §6, §8, §9).
 *
 * Locks are per aggregate (`progress:<id>`, `queue`), never one engine-wide mutex (review F9).
 * Reads take no lock; their results carry tickets reserved before the request (§4).
 * Lifecycle, triggers and scheduling live in [SyncScheduler]; this class is one pass.
 */
class SyncEngine(
    private val repository: SyncRepository,
    private val api: PinePodsSyncApi,
    private val session: suspend () -> AuthSession?,
    /** The playback session the user is listening to now (§5.2, §5.5), or null. */
    private val activeSession: (episodeId: Int) -> String? = { null },
    /**
     * The unbroken stretch of sound going on now, null in silence: a pause keeps the session open,
     * but it no longer vouches for the position (§5.5).
     */
    private val soundRun: () -> Int? = { 1 },
    private val random: Random = Random.Default,
    /** Old id to merged id, after Room was remapped: downloads and server-copy marks follow (DEC-062). */
    private val onEpisodeIdsMerged: suspend (Map<Int, Int>) -> Unit = {},
    /** Ids of the finished downloads on this device, for the one-off merged-id check (BL-005). */
    private val deviceDownloadIds: suspend () -> Collection<Int> = { emptyList() },
    /** Remembers per account that the one-off checks ran; in memory unless the app persists it. */
    private val marks: SyncMarks = SyncMarks.InMemory(),
    /** Receives failures the pass goes on after and no report carries, with the place (BL-052). */
    private val onError: (String, Throwable) -> Unit = { _, _ -> },
    /** How rarely the label list is read while nothing here changed it: the server does not page it. */
    private val hiddenReadEveryMs: Long = HIDDEN_READ_EVERY_MS,
) {
    /** When the label list was last applied, for which account and label text. */
    private data class HiddenRead(val atElapsedMs: Long, val account: String, val generation: Int, val labelName: String?)

    @Volatile
    private var hiddenRead: HiddenRead? = null

    private val locks = ConcurrentHashMap<String, Mutex>()

    private fun lock(aggregate: String) = locks.getOrPut(aggregate) { Mutex() }

    /**
     * Only the account check (§10): run right after sign-in and at process start, so the very
     * first intent of a new session is already refused if the database is another account's
     * (review 3.6, finding 8). Returns true when quarantined.
     */
    suspend fun checkAccountNow(): Boolean = withContext(Dispatchers.IO) {
        val current = session() ?: return@withContext false
        val identity = AccountIdentity.of(current)
        repository.checkAccount(identity.fingerprint, identity.origin, identity.userId) ==
            SyncRepository.AccountCheck.QUARANTINE
    }

    /** Pull, deliver everything that is ready, report. Safe to call concurrently. */
    suspend fun syncNow(): SyncReport = withContext(Dispatchers.IO) {
        val generation = repository.databaseGeneration
        val current = session() ?: return@withContext SyncReport()
        val identity = AccountIdentity.of(current)
        if (repository.checkAccount(identity.fingerprint, identity.origin, identity.userId) ==
            SyncRepository.AccountCheck.QUARANTINE
        ) {
            return@withContext SyncReport(quarantined = true)
        }
        val failures = mutableMapOf<String, SyncFailure>()
        var delivered = 0
        var held = false
        try {
            refreshServerSettings(current)
            for (state in repository.dirtyProgress()) {
                val aggregate = "progress:${state.episodeId}"
                if (!repository.isReady(aggregate)) {
                    held = true
                    continue
                }
                lock(aggregate).withLock {
                    val fresh = repository.progress(state.episodeId)?.takeIf { it.dirty } ?: return@withLock
                    try {
                        if (deliverProgress(current, fresh)) delivered++
                        repository.clearFailure(aggregate)
                    } catch (error: SyncCallException) {
                        val failure = handle(current, aggregate, error) { category, reason ->
                            repository.deadLetterProgress(fresh, category, reason, error.excerpt)
                        }
                        failures[aggregate] = failure
                    }
                }
            }
            val queueDelivered = if (repository.isReady(QUEUE)) {
                lock(QUEUE).withLock {
                    try {
                        deliverQueue(current).also { repository.clearFailure(QUEUE) }
                    } catch (error: SyncCallException) {
                        failures[QUEUE] = handle(current, QUEUE, error) { _, _ -> }
                        false
                    }
                }
            } else {
                held = held || repository.queueIntents().isNotEmpty()
                false
            }
            held = deliverSaved(current, generation, failures) || held
            // The data of this account is gone: the rest of the pass would work on the next one with an old session.
            if (generation != repository.databaseGeneration) {
                return@withContext SyncReport(delivered, queueDelivered, null, failures, held = true)
            }
            held = deliverPodcastRemovals(current, failures) || held
            // One pass at a time: a rename may move marks that another pass is still setting.
            val returning = repository.pendingHidden(Int.MAX_VALUE).filterNot { it.hidden }.mapTo(HashSet()) { it.episodeId }
            val labelSettled = lock(DISMISSALS).withLock {
                renameHiddenLabel(current, failures).also { settled ->
                    // On a server without labels nothing is left for a later try: the choices wait for another server.
                    held = (!settled && keepsHiddenEpisodes(repository.serverVersion())) || deliverHidden(current, generation, failures) || held
                }
            }
            // After «Not listening»: bringing an episode back must not undo a later dismissal.
            held = deliverInbox(current, generation, identity, failures) || held
            val inboxMisses = (queueDelivered && repository.inbox.missesUnqueued()) ||
                (returning.isNotEmpty() && repository.inbox.isLoaded() && !repository.pendingHidden(Int.MAX_VALUE).mapTo(HashSet()) { it.episodeId }.containsAll(returning))
            if (inboxMisses && keepsInbox(repository.serverVersion())) pullInbox(current, identity)
            if (QUEUE !in failures) pullQueue(current, failures)
            if (labelSettled && QUEUE !in failures && QUEUE_READ !in failures) pullHidden(current, generation, identity.fingerprint, failures)
            recheckDownloadIds(current, identity)
            SyncReport(delivered, queueDelivered, null, failures, held = held)
        } catch (auth: AuthStop) {
            SyncReport(delivered, false, SyncFailure.AUTH, failures)
        }
    }

    // --- Progress (§5.4–§5.7) ---

    private suspend fun deliverProgress(session: AuthSession, state: ProgressState): Boolean {
        val acs = repository.autoCompleteSeconds() ?: 0
        // Whatever is sent, trust in the episode comes back only with a delivery that succeeds; a
        // rewind never brings it, because it may end in a conflict (§5.6).
        val lastContact = inContact.remove(state.episodeId)
        val delivered = when (state.kind) {
            ProgressIntentKind.PASSIVE -> deliverPassive(session, state, acs, lastContact)
            ProgressIntentKind.REWIND, ProgressIntentKind.UNCOMPLETE -> deliverRewind(session, state, acs)
            ProgressIntentKind.COMPLETE -> deliverComplete(session, state)
            ProgressIntentKind.NONE -> false
        }
        // The old calls count the time by themselves, or not at all: it must not wait for a newer server.
        if (!hasTime(state)) repository.takeListened(state.episodeId)
        return delivered
    }

    private suspend fun deliverPassive(session: AuthSession, state: ProgressState, acs: Int, lastContact: Contact?): Boolean {
        val seconds = state.positionMs / 1_000
        // A pause keeps the session open, but only sound means the user is listening here now (BL-068).
        val open = activeSession(state.episodeId)
        val run = soundRun()
        val contact = if (run != null && open != null && state.intentSession == open) Contact(open, run) else null
        val live = contact != null
        // Much played since the last report means the network was away without a failed pass: the read
        // before the report also finds a dead connection before the played time leaves the row (BL-064).
        val trusted = live && contact == lastContact && state.listenedMs < TRUSTED_LISTENED_MS
        // A forward seek on a pause is a choice made here, not a report left over from the past.
        val chosenHere = open != null && state.intentSession == PlaybackSessions.seekOf(open)
        val timed = hasTime(state)
        if (!trusted) {
            // §5.5: another device may have gone on meanwhile. PinePods 0.9.3 takes a lower position
            // over the last report of the same key, and all devices share one, so the app must check.
            val ticket = repository.reserveTicket()
            val server = api.episode(session, state.episodeId) ?: throw deleted()
            repository.observeProgress(ticket, server)
            val base = state.baseServerPositionSeconds
            // Somebody rewound after our knowledge: only playback going on now may push it forward again.
            // A server that is told the time of our place decides that itself (BL-064).
            if (!timed && !live && !chosenHere && base != null && server.listenSeconds < base) {
                val dropped = repository.dropProgressIntent(state, "stale passive after a rewind elsewhere")
                observeAfterWrite(session, state.episodeId) // the row is clean now and takes the server's place
                return dropped
            }
            if (server.listenSeconds >= seconds) {
                return repository.dropProgressIntent(state, "server already ahead")
            }
        }
        repository.noteSent(state.episodeId, state.positionMs)
        val answer = if (timed) report(session, state) else null
        if (answer != null) {
            if (!answer.applied) return yieldToNewer(session, state)
            val confirmed = repository.confirmProgress(state.episodeId, state.intentCounter, answer.knowledge())
            if (answer.completed || inAutoCompleteWindow(state, acs) || needsMergeCheck(state.episodeId)) observeAfterWrite(session, state.episodeId)
            if (contact != null) inContact[state.episodeId] = contact
            return confirmed
        }
        // The next tick repairs a report the server skipped; a paused or unsure one has no next tick.
        val repaired = !trusted && recordAndVerify(session, state.episodeId, seconds)
        if (trusted) api.recordListen(session, state.episodeId, seconds)
        val confirmed = repository.confirmProgress(
            state.episodeId,
            state.intentCounter,
            SyncRepository.ServerKnowledge.AtLeast(seconds),
        )
        if (repaired || inAutoCompleteWindow(state, acs) || needsMergeCheck(state.episodeId)) observeAfterWrite(session, state.episodeId)
        if (contact != null) inContact[state.episodeId] = contact
        return confirmed
    }

    private data class Contact(val session: String, val soundRun: Int)

    /**
     * The stretch of playback whose last delivery for the episode reached the server, in this
     * process. It goes on sending without a read; a failure, a pause or any other kind of intent
     * ends the trust (§5.5).
     */
    private val inContact = ConcurrentHashMap<Int, Contact>()

    /** Whether the server can be told when the place of [state] was observed (`POST /progress`, 0.9.3). */
    private suspend fun hasTime(state: ProgressState): Boolean = state.observed != null && takesTimes()

    private suspend fun takesTimes(): Boolean = serverAtLeast(repository.serverVersion(), 9, 3) ?: false

    /**
     * A place this process stored, or may have stored ([updatedAt] is null: the answer was lost), to
     * tell it from one of another device: all share one key. The server dated it no later than
     * [datedByMs], so an intent made after that cannot lose to it.
     */
    private data class OwnPlace(val position: Long, val updatedAt: Long?, val madeAtMs: Long, val datedByMs: Long, val generation: Int)

    private val ownPlaces = ConcurrentHashMap<Int, List<OwnPlace>>()

    private fun knownPlaces(episodeId: Int): List<OwnPlace> =
        ownPlaces[episodeId].orEmpty().filter { it.generation == repository.databaseGeneration }

    private fun noteOwnPlace(episodeId: Int, position: Long, madeAtMs: Long) {
        // A report whose answer was lost may still arrive. 0 is what any device's reset looks like.
        val datedBy = if (position == 0L) repository.nowMs() + DATE_STEP_MS else Long.MAX_VALUE
        // A retry of the same intent must not push the other places out.
        val others = knownPlaces(episodeId).filterNot { it.position == position && abs(it.madeAtMs - madeAtMs) < DATE_STEP_MS }
        ownPlaces[episodeId] = (others + OwnPlace(position, null, madeAtMs, datedBy, repository.databaseGeneration)).takeLast(OWN_PLACES)
    }

    /**
     * Whether the place on the server is a report of ours that the user has moved back from since, and
     * not one of a device that went further. After a restart only the furthest sent place is known.
     */
    private fun isOwnPlace(state: ProgressState, server: ServerEpisode): Boolean {
        val madeAt = state.observed?.let(repository::madeAtMs) ?: return false
        return state.maxSentPositionMs / 1_000 == server.listenSeconds ||
            knownPlaces(state.episodeId).any { it.position == server.listenSeconds && it.madeAtMs <= madeAt }
    }

    /**
     * Reports the place of [state] with its age and the time played since the last report (BL-064).
     * Null when the server turned out to have no such endpoint. With [asOfNow] the place counts as
     * chosen now: after our own reset, which the server dated later than the intent.
     *
     * The server dates a place on arrival, so a report that travelled long may look newer than what the
     * user did meanwhile. When the stored place is ours and was made before this one, nobody else wrote
     * since, and this one goes again as of now.
     */
    private suspend fun report(session: AuthSession, state: ProgressState, asOfNow: Boolean = false): PinePodsSyncApi.ProgressAnswer? {
        val id = state.episodeId
        val seconds = state.positionMs / 1_000
        val observed = state.observed ?: return null
        val ageMs = if (asOfNow) null else repository.ageMs(observed)
        val madeAt = repository.madeAtMs(observed)
        val generation = repository.databaseGeneration
        val known = knownPlaces(id)
        val answer = try {
            val first = sendListened(id) { listened -> api.reportProgress(session, id, seconds, ageMs, listened) } ?: return null
            val lostToOurselves = !first.applied && known.any {
                it.position == first.position && (it.updatedAt == null || it.updatedAt == first.updatedAt) &&
                    madeAt in it.madeAtMs..it.datedByMs
            }
            (if (lostToOurselves) api.reportProgress(session, id, seconds, ageMs = null, listened = 0) else first) ?: return null
        } catch (error: SyncCallException) {
            if (!error.neverProcessed()) noteOwnPlace(id, seconds, madeAt)
            throw error
        }
        if (answer.applied) {
            ownPlaces[id] = listOf(OwnPlace(answer.position, answer.updatedAt, madeAt, repository.nowMs() + DATE_STEP_MS, generation))
        } else {
            ownPlaces.remove(id)
        }
        return answer
    }

    /** The played time leaves the row before the request and returns only if the server surely did not take it. */
    private suspend fun <T> sendListened(episodeId: Int, send: (Long) -> T): T {
        val listened = repository.takeListened(episodeId)
        return try {
            send(listened)
        } catch (error: SyncCallException) {
            if (error.neverProcessed()) repository.returnListened(episodeId, listened)
            throw error
        }
    }

    private fun SyncCallException.neverProcessed(): Boolean =
        (httpCode != null && httpCode in 400..499 && httpCode != 408) ||
            cause is ConnectException || cause is UnknownHostException || cause is NoRouteToHostException

    private fun PinePodsSyncApi.ProgressAnswer.knowledge() = SyncRepository.ServerKnowledge.Exactly(position, completed)

    /** The server holds a place observed after ours: it is the one to go on from. */
    private suspend fun yieldToNewer(session: AuthSession, state: ProgressState): Boolean {
        val dropped = repository.dropProgressIntent(state, "a newer place is on the server")
        observeAfterWrite(session, state.episodeId)
        return dropped
    }

    /**
     * Time played before a completion, which itself sends no time. It goes with the server's place and
     * is older than the completion, so nothing moves; a failure only loses the count, never the delivery.
     */
    private suspend fun creditListened(session: AuthSession, state: ProgressState, server: ServerEpisode) {
        val observed = state.observed ?: return
        if (!takesTimes()) return
        try {
            sendListened(state.episodeId) { listened ->
                if (listened > 0) api.reportProgress(session, state.episodeId, server.listenSeconds, repository.ageMs(observed), listened)
            }
        } catch (error: SyncCallException) {
            repository.log("progress.listened", "episode=${state.episodeId} ${error.failure} ${error.httpCode ?: ""}")
        }
    }

    /**
     * The way of a server before 0.9.3, and of a place whose time is unknown.
     *
     * Sends a position and makes sure it is there. PinePods 0.9.3 answers 200 but skips a position
     * equal to the key's previous report, which it remembers even when the database write failed
     * (handlers/progress.rs `record_untimed_position`, BL-062). Then the position goes through
     * `POST /progress`, which has no such memory. An older server never needs it: there the record
     * only grows, so the read shows at least [seconds]. True when the repair ran: the caller reads the result.
     */
    private fun recordAndVerify(session: AuthSession, episodeId: Int, seconds: Long): Boolean {
        api.recordListen(session, episodeId, seconds)
        val read = api.episode(session, episodeId) ?: throw deleted()
        if (read.completed || read.listenSeconds >= seconds) return false
        api.setPosition(session, read.currentId, seconds)
        return true
    }

    /** Episodes whose id was read back once in this process (merge check, FINDINGS V-02). */
    private val mergeChecked = ConcurrentHashMap.newKeySet<Int>()

    /**
     * On 0.9.1+ an id the app holds may have been merged into another episode at the upgrade. One
     * read per episode and process shows it ([ServerEpisode.currentId]); 0.9.0 never merges.
     */
    private suspend fun needsMergeCheck(episodeId: Int): Boolean {
        if (episodeId in mergeChecked) return false
        if (!mergesIds(repository.serverVersion())) return false
        return mergeChecked.add(episodeId)
    }

    private suspend fun deliverRewind(session: AuthSession, state: ProgressState, acs: Int): Boolean {
        if (state.kind == ProgressIntentKind.REWIND && inAutoCompleteWindow(state, acs)) {
            // §5.7: "replay the last minute" cannot be represented on the server.
            return repository.dropProgressIntent(state, "rewind inside the auto-complete window stays local")
        }
        var current = state
        // The reset is done, by this pass or by an earlier one whose second half did not get through.
        var resumed = current.rewindPhase == RESET_DONE
        val ticket = repository.reserveTicket()
        val server = api.episode(session, current.episodeId) ?: throw deleted()
        if (!resumed) {
            // Our reset left, its answer never came, and the episode is at 0: it was done.
            if (current.rewindPhase == RESET_SENT && !server.completed && server.listenSeconds == 0L) {
                repository.advanceRewindPhase(current.episodeId, requireNotNull(current.rewindBaseCounter))
                current = repository.progress(current.episodeId) ?: return false
                resumed = true
            }
        }
        if (!resumed) {
            repository.observeProgress(ticket, server)
            val base = current.baseServerPositionSeconds
            if (base != null && server.listenSeconds > base + AHEAD_TOLERANCE_S && !server.completed &&
                current.kind == ProgressIntentKind.REWIND && !isOwnPlace(current, server)
            ) {
                // §5.6: another device went further after our knowledge; do not roll it back.
                throw SyncCallException(SyncFailure.PERMANENT, excerpt = CONFLICT_AHEAD)
            }
            if (current.kind == ProgressIntentKind.REWIND && !server.completed && hasTime(current)) {
                // A place with a time may go back by itself: no reset, the server is never at 0 (BL-064).
                repository.noteSent(current.episodeId, current.positionMs)
                val answer = report(session, current)
                if (answer != null && !answer.applied) {
                    if (base != null && answer.position > base + AHEAD_TOLERANCE_S && !answer.completed) {
                        // §5.6, in the moment since the read.
                        observeAfterWrite(session, current.episodeId)
                        throw SyncCallException(SyncFailure.PERMANENT, excerpt = CONFLICT_AHEAD)
                    }
                    return yieldToNewer(session, current)
                }
                if (answer != null) {
                    val confirmed = repository.confirmProgress(current.episodeId, current.intentCounter, answer.knowledge())
                    if (answer.completed || needsMergeCheck(current.episodeId)) observeAfterWrite(session, current.episodeId)
                    return confirmed
                }
            }
            if (current.kind == ProgressIntentKind.REWIND && !server.completed &&
                current.positionMs / 1_000 >= server.listenSeconds
            ) {
                // Nothing to roll back on the server: a plain record is enough (§5.1, S49).
                repository.noteSent(current.episodeId, current.positionMs)
                val repaired = recordAndVerify(session, current.episodeId, current.positionMs / 1_000)
                val confirmed = repository.confirmProgress(
                    current.episodeId,
                    current.intentCounter,
                    SyncRepository.ServerKnowledge.AtLeast(current.positionMs / 1_000),
                )
                if (repaired) observeAfterWrite(session, current.episodeId)
                return confirmed
            }
            reset(session, current)
            repository.advanceRewindPhase(current.episodeId, requireNotNull(current.rewindBaseCounter))
            current = repository.progress(current.episodeId) ?: return false
        }
        val found = server.takeIf { resumed && current.positionMs > 0 }
        // After our reset another device listened past the rewind's position: that is newer (BL-068).
        val ahead = found?.takeIf { it.completed || it.listenSeconds >= current.positionMs / 1_000 }
        // Phase 1, in the same pass (§5.4): the window with 0 on the server stays minimal.
        if (current.positionMs > 0 && ahead == null) {
            repository.noteSent(current.episodeId, current.positionMs)
            // The reset is dated later than the intent, so the place goes without its time, unless
            // another device has left 0 since: then the time decides (BL-064).
            val answer = if (hasTime(current)) report(session, current, asOfNow = found == null || found.listenSeconds == 0L) else null
            if (answer == null) recordAndVerify(session, current.episodeId, current.positionMs / 1_000)
            if (answer != null && !answer.applied) return yieldToNewer(session, current)
        }
        val confirmed = repository.confirmProgress(
            current.episodeId,
            current.intentCounter,
            SyncRepository.ServerKnowledge.Exactly(ahead?.listenSeconds ?: (current.positionMs / 1_000), ahead?.completed ?: false),
        )
        observeAfterWrite(session, current.episodeId)
        return confirmed
    }

    /** Phase 0 of a rewind. The row says it left, so a lost answer or a dead process does not hide it. */
    private suspend fun reset(session: AuthSession, state: ProgressState) {
        val base = requireNotNull(state.rewindBaseCounter)
        val madeAt = state.observed?.let(repository::madeAtMs)
        repository.markResetSent(state.episodeId, base, sent = true)
        try {
            api.markUncompleted(session, state.episodeId)
        } catch (error: SyncCallException) {
            if (error.neverProcessed()) {
                repository.markResetSent(state.episodeId, base, sent = false)
            } else if (madeAt != null) {
                noteOwnPlace(state.episodeId, 0, madeAt)
            }
            throw error
        }
        // The user may have moved on while the reset travelled; that choice is older than its date.
        if (madeAt != null) noteOwnPlace(state.episodeId, 0, madeAt)
    }

    private suspend fun deliverComplete(session: AuthSession, state: ProgressState): Boolean {
        api.markCompleted(session, state.episodeId)
        // mark_episode_completed answers 200 even for a deleted episode, and silently does nothing
        // when the episode has no duration (API.md §2): confirm only what the read shows (§5.4).
        val read = api.episode(session, state.episodeId) ?: throw deleted()
        if (!read.completed) throw SyncCallException(SyncFailure.PERMANENT, excerpt = COMPLETE_NOT_APPLIED)
        val confirmed = repository.confirmProgress(
            state.episodeId,
            state.intentCounter,
            SyncRepository.ServerKnowledge.AtLeast((state.durationMs ?: state.positionMs) / 1_000, completed = true),
        )
        creditListened(session, state, read) // before the row may move to a merged id
        observeAfterWrite(session, state.episodeId)
        return confirmed
    }

    private suspend fun observeAfterWrite(session: AuthSession, episodeId: Int) {
        val ticket = repository.reserveTicket()
        val server = api.episode(session, episodeId) ?: return
        if (server.currentId != episodeId) {
            // The write reached the merged episode (the server rewrote the id); the local row follows.
            merged(mapOf(episodeId to server.currentId))
            repository.observeProgress(ticket, server.copy(episodeId = server.currentId))
        } else {
            repository.observeProgress(ticket, server)
        }
    }

    private suspend fun merged(aliases: Map<Int, Int>) {
        if (aliases.isEmpty()) return
        repository.remapEpisodeIds(aliases)
        reporting("merged ids", onError) { onEpisodeIdsMerged(aliases) }
    }

    /**
     * Ids of [ids] the server merged into another episode (0.9.1+), from `get_episode_metadata`,
     * which answers for the merged episode with its own `episodeid`. Deleted episodes are absent.
     */
    private fun aliasesOf(session: AuthSession, ids: Collection<Int>): Pair<Map<Int, Int>, Set<Int>> {
        val aliases = mutableMapOf<Int, Int>()
        val deleted = mutableSetOf<Int>()
        ids.distinct().filter { it > 0 }.forEach { id ->
            val episode = api.episode(session, id)
            when {
                episode == null -> deleted += id
                episode.currentId != id -> aliases[id] = episode.currentId
            }
        }
        return aliases to deleted
    }

    /**
     * Once per account on 0.9.1+: a download whose id the engine never touches again (not queued,
     * no pending progress) would keep the pre-merge id, so its podcast page shows it as not
     * downloaded (FINDINGS V-02, BL-005). Aliases come only from the upgrade migration (0.9.2
     * migration_082_shared_episodes, which may rerun), never at run time, so the check runs once
     * per server version. It stays off the delivery path's cost: at most [DOWNLOAD_IDS_PER_PASS]
     * reads per pass, each id remembered once answered, a transient failure retried in later
     * passes up to [DOWNLOAD_ID_ATTEMPTS] times per process, and one pass at a time.
     */
    private suspend fun recheckDownloadIds(session: AuthSession, identity: AccountIdentity) {
        val version = repository.serverVersion() ?: return
        if (!mergesIds(version)) return
        val key = "$DOWNLOAD_IDS_CHECK${identity.fingerprint}:$version"
        if (marks.isDone(key)) return
        if (!downloadIdsLock.tryLock()) return
        try {
            val waiting = reporting("download ids", onError) { deviceDownloadIds() }?.distinct()?.filter { it > 0 }
                ?.filterNot { marks.isDone("$key:$it") }
                ?: return
            val aliases = mutableMapOf<Int, Int>()
            for (id in waiting.take(DOWNLOAD_IDS_PER_PASS)) {
                val answered = try {
                    api.episode(session, id)?.currentId?.takeIf { it != id }?.let { aliases[id] = it }
                    true
                } catch (error: SyncCallException) {
                    when (error.failure) {
                        SyncFailure.AUTH -> throw AuthStop()
                        SyncFailure.PERMANENT, SyncFailure.PROTOCOL -> true
                        // Probably the server or the network: try the rest in a later pass.
                        else -> (downloadIdFailures.merge(id, 1, Int::plus) ?: 0) >= DOWNLOAD_ID_ATTEMPTS
                    }
                }
                if (answered) marks.markDone("$key:$id")
                if (!answered) break
            }
            if (aliases.isNotEmpty()) mergedUnderLocks(aliases)
            if (waiting.none { !marks.isDone("$key:$it") }) marks.markDone(key)
        } finally {
            downloadIdsLock.unlock()
        }
    }

    /** [merged] outside a delivery: the queue and the old ids' progress must not be mid-delivery. */
    private suspend fun mergedUnderLocks(aliases: Map<Int, Int>) {
        val progressLocks = aliases.keys.sorted().map { lock("progress:$it") }
        lock(QUEUE).withLock {
            progressLocks.forEach { it.lock() }
            try {
                merged(aliases)
            } finally {
                progressLocks.asReversed().forEach { it.unlock() }
            }
        }
    }

    private val downloadIdsLock = Mutex()
    private val downloadIdFailures = ConcurrentHashMap<Int, Int>()

    private fun inAutoCompleteWindow(state: ProgressState, acs: Int): Boolean {
        val duration = state.durationMs ?: return false
        return acs > 0 && duration > 0 && (duration - state.positionMs) / 1_000 <= acs
    }

    // --- Queue (§6.4) ---

    private suspend fun deliverQueue(session: AuthSession): Boolean {
        val all = repository.queueIntents()
        if (all.isEmpty()) return false
        val kept = QueueCompaction.compact(all)
        repository.dropQueueIntents(all.filterNot { intent -> kept.any { it.operationId == intent.operationId } })

        val superseded = repository.queueDependencies().superseded
        repository.dropQueueIntents(kept.filter { it.operationId in superseded })
        // Adds whose episode the server did not show this pass: they wait for the next one (§1.6).
        val rechecking = mutableSetOf<Int>()

        repeat(MAX_QUEUE_ATTEMPTS) {
            // Re-read every attempt: an attempt may dead-letter intents (orphans, S53).
            val waiting = repository.queueDependencies().waiting
            val rows = api.queue(session)
            val server = ServerQueueCanon.canonical(rows)
            val pending = repository.queueIntents().filterNot { it.operationId in waiting }
            val held = heldBehind(pending, rechecking)
            val ready = pending.filterNot { it.operationId in held }
            if (ready.isEmpty()) return false
            // A removal, move or anchor naming an id the server queue lacks may name an episode the
            // server merged (0.9.1+): without the new id a removal would be confirmed but lost.
            val absent = ready.flatMap(::referencedIds).filter { it !in server }
            if (absent.isNotEmpty()) {
                val aliases = aliasesOf(session, absent).first
                if (aliases.isNotEmpty()) {
                    merged(aliases)
                    return@repeat
                }
            }
            val desired = QueueRebase.rebase(server, ready).filter { it > 0 }.distinct()

            val added = desired.filterNot { it in server }
            val removed = server.filterNot { it in desired }
            // 0.9.2 answers 404 for an episode outside the user's podcasts (require_episode_owner):
            // that one is checked below, the others go on.
            val refused = added.filterNot { queuePodOrRefused(session, it) }
            if (refused.isNotEmpty()) {
                val (aliases, deleted) = aliasesOf(session, refused)
                if (aliases.isNotEmpty()) {
                    merged(aliases)
                    return@repeat
                }
                // An episode whose metadata still answers was refused for another reason: it waits and
                // is tried again, it is never called deleted (review of 14.12.2026).
                rechecking += refused
                val existing = refused.toSet() - deleted
                // Seen alive: a stamp from an earlier 404 no longer counts toward a deletion.
                forgetStamps(ready, existing, MISSING_ON_SERVER)
                refusedButExisting(ready, existing)
                missingFromServer(ready, deleted)
                return@repeat
            }
            removed.forEach { api.removeQueued(session, it) }
            val afterMembership = server.filterNot { it in removed } + added
            // Where the server puts an added episode is its own choice (PinePods 0.9.1+ puts it at the top,
            // "play next"; earlier versions at the end), so after any addition the whole order is sent.
            if (added.isNotEmpty() || afterMembership != desired || ServerQueueCanon.hasTies(rows)) api.reorder(session, desired)

            val verified = ServerQueueCanon.canonical(api.queue(session))
            if (verified == desired) {
                repository.confirmQueue(ready.map { it.operationId }, verified)
                // An add once missing and now queued keeps no stamp.
                val queued = ready.filterIsInstance<QueueIntent.Add>().map { it.episodeId }.toSet()
                forgetStamps(ready, queued, MISSING_ON_SERVER)
                forgetStamps(ready, queued, REFUSED_BY_SERVER)
                return true
            }
            // Queued under another id: the server merged the episode and queued the merged one.
            val (aliases, deleted) = aliasesOf(session, added.filter { it !in verified })
            if (aliases.isNotEmpty()) {
                merged(aliases)
                return@repeat
            }
            // Queued but invisible: the episode was deleted on the server (S53, orphan rows).
            val orphans = deleted.toList()
            if (orphans.isNotEmpty()) {
                orphans.forEach { api.removeQueued(session, it) }
                rechecking += orphans
                missingFromServer(ready, orphans.toSet())
                return@repeat
            }
            // Otherwise another client edited the queue in between: retry on a fresh read.
        }
        throw SyncCallException(SyncFailure.TRANSIENT, excerpt = "queue changed concurrently")
    }

    /** False when the server refuses the episode with 404 (0.9.2: not in the user's podcasts). */
    private fun queuePodOrRefused(session: AuthSession, episodeId: Int): Boolean = try {
        api.queuePod(session, episodeId)
        true
    } catch (error: SyncCallException) {
        if (error.httpCode != 404) throw error
        false
    }

    /**
     * Adds of [ids] the server neither queued nor knows for this user. A 404 says «not in your
     * podcasts now», not «deleted» (0.9.2 `require_episode_owner`); 11.12.2026 one pass called an
     * existing episode deleted. So the first sighting is stamped and the add waits; only a sighting
     * [MISSING_CONFIRM_AFTER_MS] later, across restarts, moves it to the dead letter as [EPISODE_DELETED].
     */
    private suspend fun missingFromServer(ready: List<QueueIntent>, ids: Set<Int>) {
        val now = repository.wallTimeMs()
        val confirmed = addsDueAfter(ready, ids, MISSING_ON_SERVER, now, MISSING_CONFIRM_AFTER_MS)
        if (confirmed.isEmpty()) return
        repository.deadLetterQueueIntents(confirmed, SyncFailure.PERMANENT, EPISODE_DELETED)
        confirmed.forEach { marks.forget(MISSING_ON_SERVER + it.operationId) }
    }

    /**
     * Adds the server refuses although the episode's metadata answers. They are tried on every pass,
     * and after [REFUSED_GIVE_UP_AFTER_MS] go to the dead letter as [QUEUE_REFUSED], so a stuck add
     * cannot hold the rest of the queue forever.
     */
    private suspend fun refusedButExisting(ready: List<QueueIntent>, ids: Set<Int>) {
        val now = repository.wallTimeMs()
        val given = addsDueAfter(ready, ids, REFUSED_BY_SERVER, now, REFUSED_GIVE_UP_AFTER_MS)
        if (given.isEmpty()) return
        repository.deadLetterQueueIntents(given, SyncFailure.PERMANENT, QUEUE_REFUSED)
        given.forEach { marks.forget(REFUSED_BY_SERVER + it.operationId) }
    }

    /** Adds of [ids] first stamped at least [afterMs] ago; others get a stamp. A day-old stamp starts over. */
    private fun addsDueAfter(ready: List<QueueIntent>, ids: Set<Int>, prefix: String, now: Long, afterMs: Long): List<QueueIntent.Add> =
        ready.filterIsInstance<QueueIntent.Add>().filter { it.episodeId in ids }.filter { add ->
            val key = prefix + add.operationId
            val since = marks.stampedAt(key)?.takeIf { now - it < STAMP_STALE_AFTER_MS }
            if (since == null) marks.stamp(key, now)
            since != null && now - since >= afterMs
        }

    private fun forgetStamps(ready: List<QueueIntent>, ids: Set<Int>, prefix: String) {
        ready.filterIsInstance<QueueIntent.Add>().filter { it.episodeId in ids }
            .map { prefix + it.operationId }.filter { marks.stampedAt(it) != null }.forEach(marks::forget)
    }

    /**
     * Operation ids of [intents] (in queue order) that wait with the adds of [rechecking]: the first
     * such add and everything after it. Positions are relative (FIRST, LAST, AFTER), so a later intent
     * sent alone would land in another place, or be confirmed against a queue without that episode
     * and lost (reviews of 14.12.2026, P0: the user's order and newest intent win).
     */
    private fun heldBehind(intents: List<QueueIntent>, rechecking: Set<Int>): Set<String> {
        val first = intents.indexOfFirst { it is QueueIntent.Add && it.episodeId in rechecking }
        if (first < 0) return emptySet()
        return intents.drop(first).mapTo(mutableSetOf()) { it.operationId }
    }

    /** Ids an intent refers to other than the one it adds: subjects of REMOVE/MOVE, AFTER anchors. */
    private fun referencedIds(intent: QueueIntent): List<Int> = when (intent) {
        is QueueIntent.Add -> listOfNotNull(intent.anchor.episodeId)
        is QueueIntent.Move -> listOfNotNull(intent.episodeId, intent.anchor.episodeId)
        is QueueIntent.Remove -> listOf(intent.episodeId)
        is QueueIntent.Clear -> emptyList()
    }

    // --- Saved episodes and subscriptions (§7) ---

    /**
     * Returns true when something was left for later. Stops when the data of this account is gone: what
     * waits then was chosen in the next one, and [session] is not its session.
     */
    private suspend fun deliverSaved(session: AuthSession, generation: Int, failures: MutableMap<String, SyncFailure>): Boolean {
        var held = false
        for (listed in repository.pendingSaved()) {
            val aggregate = "saved:${listed.episodeId}"
            if (!repository.isReady(aggregate)) {
                held = true
                continue
            }
            lock(aggregate).withLock {
                // Another pass may have delivered a newer choice since the list was read.
                val item = repository.savedChoice(listed.episodeId) ?: return@withLock
                if (generation != repository.databaseGeneration) return true
                try {
                    if (item.desiredSaved) {
                        api.saveEpisode(session, item.episodeId)
                    } else {
                        api.removeSavedEpisode(session, item.episodeId)
                    }
                    repository.confirmSaved(item.episodeId, item.sequence, generation)
                    if (generation != repository.databaseGeneration) return true
                    repository.clearFailure(aggregate)
                } catch (error: SyncCallException) {
                    if (generation != repository.databaseGeneration) return true
                    failures[aggregate] = handle(session, aggregate, error) { category, reason ->
                        repository.deadLetterOutboxRow(aggregate, item.episodeId.toString(), item.sequence, category, reason) {
                            repository.dropSaved(item.episodeId, item.sequence)
                        }
                    }
                }
            }
        }
        return held
    }

    /** Returns true when something was left to its backoff. */
    private suspend fun deliverPodcastRemovals(session: AuthSession, failures: MutableMap<String, SyncFailure>): Boolean {
        var held = false
        for (item in repository.pendingPodcastRemovals()) {
            val aggregate = "podcast:${item.podcastId}"
            if (!repository.isReady(aggregate)) {
                held = true
                continue
            }
            lock(aggregate).withLock {
                try {
                    api.removePodcast(session, item.podcastId)
                    repository.confirmPodcastRemoval(item.operationId, item.podcastId)
                    repository.clearFailure(aggregate)
                } catch (error: SyncCallException) {
                    failures[aggregate] = handle(session, aggregate, error) { category, reason ->
                        repository.deadLetterOutboxRow(aggregate, item.operationId, item.sequence, category, reason) {
                            repository.dropPodcastRemoval(item.operationId)
                        }
                    }
                }
            }
        }
        return held
    }

    // --- «Not listening» (§7.1) ---

    /**
     * The label text changed in the settings. Until the server has it, neither choices nor the list move:
     * by the new name the episodes would look unmarked. Returns false while it waits.
     */
    private suspend fun renameHiddenLabel(session: AuthSession, failures: MutableMap<String, SyncFailure>): Boolean {
        var sent = repository.hiddenLabel() ?: return true
        val from = sent.renameFrom ?: return true
        if (!keepsHiddenEpisodes(repository.serverVersion()) || !repository.isReady(HIDDEN_LABEL_RENAME)) return false
        var old: ServerLabel? = null
        return try {
            val labels = api.labels(session)
            old = if (from == HIDDEN_LABEL_UNSEEN) {
                labels.named(renameCandidates(sent.renameFromNames))
            } else {
                labels.firstOrNull { it.id == from }
            }
            // Its id is kept before the request: by the new name it could not be found again.
            if (from == HIDDEN_LABEL_UNSEEN && old != null) sent = repository.foundHiddenRename(sent, old.id) ?: return false
            val name = sent.name ?: return true
            val taken = labels.firstOrNull { it.id != old?.id && it.name.equals(name, ignoreCase = true) }
            when {
                old == null -> repository.settleHiddenRename(sent, taken?.id, taken?.name)
                taken != null -> moveLabelled(session, sent, old, taken)
                else -> {
                    if (old.name != name) api.renameLabel(session, old, name)
                    repository.settleHiddenRename(sent, old.id, null)
                }
            }
            repository.clearFailure(HIDDEN_LABEL_RENAME)
            hiddenRead = null
            true
        } catch (error: SyncCallException) {
            // Deleted since the list was read: the next pass sees it. A name that stays taken though the
            // list does not show it (409) is given up after a few attempts, or nothing would be hidden again.
            val seen = when {
                error.isLabelGone() || noSuchRoute(error) -> error.asTransient()
                error.httpCode == 409 -> SyncCallException(SyncFailure.PERMANENT, 409, error.excerpt, cause = error)
                else -> error
            }
            failures[HIDDEN_LABEL_RENAME] = handle(session, HIDDEN_LABEL_RENAME, seen) { _, _ ->
                repository.settleHiddenRename(sent, old?.id, old?.name)
            }
            false
        }
    }

    /** The user already has a label with the new name: the episodes go there. The old label stays, empty. */
    private suspend fun moveLabelled(session: AuthSession, sent: HiddenLabelEntity, from: ServerLabel, to: ServerLabel) {
        val chunks = api.labelledEpisodes(session).filter { it.labelId == from.id }.map { it.episodeId }.chunked(LABEL_CHUNK)
        chunks.forEach { ids ->
            try {
                api.setLabelled(session, to.id, ids, assigned = true)
            } catch (error: SyncCallException) {
                if (!error.isEpisodeGone()) throw error
                // One of them is deleted and the server refused all: the rest still go.
                ids.forEach { id ->
                    try {
                        api.setLabelled(session, to.id, listOf(id), assigned = true)
                    } catch (single: SyncCallException) {
                        if (!single.isEpisodeGone()) throw single
                    }
                }
            }
        }
        // All of them are there, so an interruption below loses nothing: the old label is not ours any more.
        repository.settleHiddenRename(sent, to.id, to.name, moved = true)
        try {
            chunks.forEach { ids -> api.setLabelled(session, from.id, ids, assigned = false) }
        } catch (error: SyncCallException) {
            onError(HIDDEN_LABEL_RENAME, error)
        }
    }

    private fun List<ServerLabel>.named(names: Collection<String>) =
        names.firstNotNullOfOrNull { name -> firstOrNull { it.name.equals(name, ignoreCase = true) } }

    /** Returns true when something was left for later. */
    private suspend fun deliverHidden(session: AuthSession, generation: Int, failures: MutableMap<String, SyncFailure>): Boolean {
        val pending = repository.pendingHidden()
        if (pending.isEmpty()) return false
        hiddenRead = null
        // The choice waits for a server that can keep it; the pass has nothing left to do for it.
        if (!keepsHiddenEpisodes(repository.serverVersion())) return false
        var held = false
        // As stored once the server's list was read; null means read it again.
        var label: HiddenLabelEntity? = null
        for (listed in pending) {
            val aggregate = "hidden:${listed.episodeId}"
            if (!repository.isReady(aggregate)) {
                held = true
                continue
            }
            // Another pass may have delivered a newer choice since the list was read.
            val item = repository.hiddenChoice(listed.episodeId)?.takeIf { it.dirty } ?: continue
            try {
                // Another text chosen meanwhile: the rest belongs to that label, and the next pass knows it.
                var to = label ?: findHiddenLabel(session, generation)?.also { label = it } ?: return true
                if (item.hidden) {
                    if (to.labelId == null) to = createHiddenLabel(session, generation, to)?.also { label = it } ?: return true
                    api.setLabelled(session, requireNotNull(to.labelId), listOf(item.episodeId), assigned = true)
                    api.dismissFromInbox(session, listOf(item.episodeId))
                } else {
                    to.labelId?.let { api.unlabel(session, it, item.episodeId) }
                    if (!repository.inbox.dismissedSince(item.episodeId, item.intentCounter)) api.restoreToInbox(session, listOf(item.episodeId))
                }
                if (!repository.confirmHidden(item.episodeId, item.intentCounter, to)) {
                    held = true
                    label = null
                }
                repository.clearFailure(aggregate)
            } catch (error: SyncCallException) {
                // Deleted by another client between the two calls, or the server lost its labels: it waits.
                val labelGone = error.isLabelGone() || noSuchRoute(error)
                failures[aggregate] = handle(session, aggregate, if (labelGone) error.asTransient() else error) { category, reason ->
                    repository.deadLetterOutboxRow(aggregate, item.episodeId.toString(), item.intentCounter, category, reason) {
                        repository.dropHidden(item.episodeId, item.intentCounter)
                    }
                }
                // Without the label nothing else gets through either: no request per episode. A failure of
                // this episode alone does not stop the others (S15).
                if (labelGone || label == null || (item.hidden && label?.labelId == null)) return true
            }
        }
        return held
    }

    private fun PinePodsSyncApi.unlabel(session: AuthSession, labelId: Int, episodeId: Int) = try {
        setLabelled(session, labelId, listOf(episodeId), assigned = false)
    } catch (error: SyncCallException) {
        if (!error.isLabelGone()) throw error else Unit // the label took its marks with it
    }

    /** The server puts its error class first: «Not found: Label not found» (error.rs at aea1609). */
    private fun SyncCallException.isLabelGone() = httpCode == 404 && excerpt.orEmpty().endsWith(LABEL_GONE)

    private fun SyncCallException.isEpisodeGone() = httpCode == 404 && EPISODE_GONE.containsMatchIn(excerpt.orEmpty())

    private fun SyncCallException.asTransient() = SyncCallException(SyncFailure.TRANSIENT, httpCode, excerpt, cause = this)

    /** A server put back to an older version while the app runs: its version is read again, the choice waits. */
    private fun noSuchRoute(error: SyncCallException): Boolean {
        val missing = error.httpCode == 404 && !error.isLabelGone() && !error.isEpisodeGone()
        if (missing) serverSettingsReadAt = null
        return missing
    }

    private suspend fun findHiddenLabel(session: AuthSession, generation: Int): HiddenLabelEntity? {
        // Before the request: a label chosen during it must be noticed.
        val own = repository.hiddenLabel()
        return findHiddenLabel(generation, own, api.labels(session))
    }

    /** Our label by its name, then by the id this device remembers, for a label renamed elsewhere (DEC-092). */
    private suspend fun findHiddenLabel(
        generation: Int,
        own: HiddenLabelEntity?,
        labels: List<ServerLabel>,
    ): HiddenLabelEntity? {
        val found = labels.named(own?.name?.let(::listOf) ?: defaultHiddenLabelNames) ?: labels.firstOrNull { it.id == own?.labelId }
        return repository.rememberHiddenLabel(generation, own, found?.id, found?.name)
    }

    private suspend fun createHiddenLabel(session: AuthSession, generation: Int, own: HiddenLabelEntity): HiddenLabelEntity? {
        val name = own.name ?: defaultHiddenLabelName()
        return try {
            repository.rememberHiddenLabel(generation, own, api.createLabel(session, name, HIDDEN_LABEL_COLOR), name)
        } catch (error: SyncCallException) {
            if (error.httpCode != 409) throw error
            val current = repository.hiddenLabel()
            // Another text chosen meanwhile: the answer is not about that one.
            if (current?.name != own.name) return null
            val labels = api.labels(session)
            // Another device made it since the list was read.
            val found = findHiddenLabel(generation, current, labels) ?: return null
            if (found.labelId != null) return found
            // The list has no such name, yet the server says it is taken: a MySQL collation ignores accents.
            // Only here: PostgreSQL keeps «все» and «всё» apart, and one of them may be the user's own.
            val spelled = labels.filter { looseLabelName(it.name) == looseLabelName(name) }.singleOrNull() ?: throw error
            repository.rememberHiddenLabel(generation, found, spelled.id, spelled.name)
        }
    }

    private suspend fun pullHidden(
        session: AuthSession,
        generation: Int,
        account: String,
        failures: MutableMap<String, SyncFailure>,
    ) {
        if (!keepsHiddenEpisodes(repository.serverVersion())) return
        val chosen = repository.hiddenLabel()?.name
        val now = SystemClock.elapsedRealtime()
        // A cleared database has a new generation: what was read before it is gone with it.
        val fresh = hiddenRead?.let {
            it.account == account && it.generation == generation && it.labelName == chosen && now - it.atElapsedMs < hiddenReadEveryMs
        }
        if (fresh == true) return
        try {
            val ticket = repository.reserveTicket()
            val labelled = api.labelledEpisodes(session)
            val own = repository.hiddenLabel()
            val labels = if (labelled.isEmpty()) emptyList() else api.labels(session)
            val label = if (labelled.isEmpty()) null else findHiddenLabel(generation, own, labels) ?: return
            val ours = labelled.filter { it.labelId == label?.labelId }.mapTo(mutableSetOf()) { it.episodeId }
            val byId = labels.associateBy { it.id }
            val shown = labelled.mapNotNull { row -> byId[row.labelId]?.let { EpisodeLabelEntity(row.episodeId, it.id, it.name, it.color) } }
            if (repository.observeHidden(generation, ticket, ours, shown)) {
                hiddenRead = HiddenRead(now, account, generation, repository.hiddenLabel()?.name)
            }
        } catch (error: SyncCallException) {
            if (error.failure == SyncFailure.AUTH) throw AuthStop()
            // A server put back to an older version has no labels; that is not a failed pass.
            if (!noSuchRoute(error)) {
                failures[HIDDEN_READ] = if (error.failure == SyncFailure.AUTH_SUSPECT) SyncFailure.TRANSIENT else error.failure
            }
            onError(HIDDEN_READ, error)
        }
    }

    // --- Inbox (§7.2) ---

    /**
     * Returns true when something was left for later. Stops when the data of this account is gone: what
     * waits then was chosen in the next one, and [session] is not its session.
     */
    private suspend fun deliverInbox(session: AuthSession, generation: Int, identity: AccountIdentity, failures: MutableMap<String, SyncFailure>): Boolean {
        val inbox = repository.inbox
        if (inbox.pendingDismissals().isEmpty() && inbox.pendingPodcasts().isEmpty()) return false
        // The choice waits for a server that can keep it; the pass has nothing left to do for it.
        if (!keepsInbox(repository.serverVersion())) return false
        var held = false
        // Something that may come back is not in the list we have.
        var returned = false
        if (repository.isReady(INBOX)) {
            // «Not listening» writes to the same list on the server, so the two never overlap.
            lock(DISMISSALS).withLock {
                for ((dismissed, rows) in inbox.pendingDismissals().groupBy { it.dismissed }) {
                    for (listed in rows.chunked(INBOX_CHUNK)) {
                        // A choice made during the requests before this one counts instead.
                        val chunk = inbox.pendingDismissals().toSet().let { now -> listed.filter { it in now } }
                        if (chunk.isEmpty()) continue
                        if (generation != repository.databaseGeneration) return true
                        try {
                            val ids = chunk.map { it.episodeId }
                            if (dismissed) api.dismissFromInbox(session, ids) else api.restoreToInbox(session, ids)
                            inbox.confirmDismissals(chunk, generation)
                            repository.clearFailure(INBOX)
                            returned = returned || !dismissed
                        } catch (error: SyncCallException) {
                            if (generation != repository.databaseGeneration) return true
                            if (inboxGone(session, error)) return@withLock
                            failures[INBOX] = handle(session, INBOX, error) { category, reason ->
                                val key = chunk.singleOrNull()?.episodeId?.toString().orEmpty()
                                repository.deadLetterOutboxRow(INBOX, key, chunk.maxOf { it.intentCounter }, category, reason) { inbox.dropDismissals(chunk) }
                            }
                        }
                    }
                }
            }
        } else {
            held = true
        }
        for (listed in inbox.pendingPodcasts()) {
            val aggregate = "podcast-inbox:${listed.podcastId}"
            if (!repository.isReady(aggregate)) {
                held = true
                continue
            }
            lock(aggregate).withLock {
                // Another pass may have delivered a newer choice since the list was read.
                val item = inbox.pendingPodcast(listed.podcastId) ?: return@withLock
                if (generation != repository.databaseGeneration) return true
                try {
                    api.setPodcastInbox(session, item.podcastId, item.shown)
                    inbox.confirmPodcast(item, generation)
                    repository.clearFailure(aggregate)
                    returned = returned || item.shown
                } catch (error: SyncCallException) {
                    if (generation != repository.databaseGeneration) return true
                    if (inboxGone(session, error)) return@withLock
                    failures[aggregate] = handle(session, aggregate, error) { category, reason ->
                        repository.deadLetterOutboxRow(aggregate, item.podcastId.toString(), item.intentCounter, category, reason) { inbox.dropPodcast(item) }
                    }
                }
            }
        }
        if (returned && inbox.isLoaded()) pullInbox(session, identity)
        return held
    }

    /** A server put back to an older version while the app runs has no such route: the choices wait for it (§7.2). */
    private suspend fun inboxGone(session: AuthSession, error: SyncCallException): Boolean {
        if (error.httpCode != 404) return false
        serverSettingsReadAt = null
        refreshServerSettings(session)
        return !keepsInbox(repository.serverVersion())
    }

    /**
     * Reads the inbox for a screen or the offline copy. Null when the list is here or the server has no
     * inbox, otherwise why it was not read: the last list stays. Reads its own list only: a pass runs
     * every few seconds of playback, and the inbox may take several pages.
     */
    suspend fun refreshInbox(): SyncFailure? = withInbox { current, identity -> pullInbox(current, identity) }

    /** Reads whether the podcast's episodes come to the inbox; a choice waiting here stays. */
    suspend fun refreshPodcastInbox(podcastId: Int): SyncFailure? = withInbox { current, identity ->
        inboxRead {
            val ticket = repository.reserveTicket()
            repository.inbox.observePodcastInbox(ticket, identity.fingerprint, podcastId, api.podcastInbox(current, podcastId))
        }
    }

    private suspend fun withInbox(read: suspend (AuthSession, AccountIdentity) -> SyncFailure?): SyncFailure? = withContext(Dispatchers.IO) {
        val current = session() ?: return@withContext null
        val identity = AccountIdentity.of(current)
        if (repository.checkAccount(identity.fingerprint, identity.origin, identity.userId) == SyncRepository.AccountCheck.QUARANTINE) {
            return@withContext null
        }
        try {
            refreshServerSettings(current)
        } catch (_: AuthStop) {
            return@withContext SyncFailure.AUTH
        }
        if (keepsInbox(repository.serverVersion())) read(current, identity) else null
    }

    private suspend fun pullInbox(session: AuthSession, identity: AccountIdentity): SyncFailure? = inboxRead {
        val ticket = repository.reserveTicket()
        repository.inbox.observeInbox(ticket, identity.fingerprint, api.inbox(session))
    }

    private suspend fun inboxRead(read: suspend () -> Unit): SyncFailure? = try {
        read()
        null
    } catch (error: SyncCallException) {
        if (error.httpCode == 404) serverSettingsReadAt = null
        onError(INBOX_READ, error)
        // One suspicious answer to a read is no reason to ask for a new sign-in (as for the queue).
        if (error.failure == SyncFailure.AUTH_SUSPECT) SyncFailure.TRANSIENT else error.failure
    }

    private suspend fun pullQueue(session: AuthSession, failures: MutableMap<String, SyncFailure>) {
        try {
            val ticket = repository.reserveTicket()
            val rows = api.queue(session)
            repository.observeQueue(ticket, rows)
            rows.forEach { row ->
                repository.observeProgress(
                    ticket,
                    ServerEpisode(row.episodeId, row.listenSeconds ?: 0, row.completed, null, queued = true),
                )
            }
        } catch (error: SyncCallException) {
            if (error.failure == SyncFailure.AUTH) throw AuthStop()
            // With nothing to send this is the only sign that the server is away (BL-059).
            // One suspicious answer to a read is no reason to ask for a new sign-in.
            failures[QUEUE_READ] = if (error.failure == SyncFailure.AUTH_SUSPECT) SyncFailure.TRANSIENT else error.failure
            onError(QUEUE_READ, error)
        }
    }

    // Once an hour, so a server updated under a running app is noticed (BL-071). Earlier the version was
    // never read again once auto-complete was saved, and the request went without its key (401), so Settings showed a dash (user, 13.11.2026; DEC-069 audit).
    private suspend fun refreshServerSettings(session: AuthSession) {
        val fresh = serverSettingsReadAt?.let { SystemClock.elapsedRealtime() - it < SETTINGS_FRESH_MS } == true
        if (fresh && repository.autoCompleteSeconds() != null && repository.serverVersion() != null) return
        runCatching { api.autoCompleteSeconds(session) }.onSuccess { seconds ->
            val version = api.version(session)
            repository.saveServerSettings(seconds, version ?: repository.serverVersion())
            if (version != null) serverSettingsReadAt = SystemClock.elapsedRealtime()
        }.onFailure { error ->
            if (error is SyncCallException && error.failure == SyncFailure.AUTH) throw AuthStop()
            onError("server settings", error)
        }
    }

    // --- Failures (§8) ---

    private suspend fun handle(
        session: AuthSession,
        aggregate: String,
        error: SyncCallException,
        deadLetter: suspend (SyncFailure, String) -> Unit,
    ): SyncFailure {
        val failure = when (error.failure) {
            SyncFailure.AUTH_SUSPECT -> if (confirmsAuthFailure(session)) SyncFailure.AUTH else SyncFailure.TRANSIENT
            else -> error.failure
        }
        when (failure) {
            SyncFailure.AUTH -> throw AuthStop()
            SyncFailure.PERMANENT -> {
                val conflict = error.excerpt == CONFLICT_AHEAD
                if (conflict || repository.attempts(aggregate) + 1 >= PERMANENT_ATTEMPTS) {
                    deadLetter(failure, if (conflict) CONFLICT_AHEAD else (error.excerpt ?: "permanent"))
                    repository.clearFailure(aggregate)
                } else {
                    repository.recordFailure(aggregate, failure, backoffMs(aggregate, null))
                }
            }
            SyncFailure.PROTOCOL -> {
                val paused = repository.attempts(aggregate) + 1 >= PERMANENT_ATTEMPTS
                repository.recordFailure(
                    aggregate,
                    failure,
                    backoffMs(aggregate, null),
                    pausedReason = if (paused) "protocol: ${error.excerpt}" else null,
                )
            }
            else -> repository.recordFailure(aggregate, failure, backoffMs(aggregate, error.retryAfterSeconds))
        }
        repository.log("failure", "$aggregate ${failure.name} ${error.httpCode ?: ""} ${error.excerpt.orEmpty()}")
        return failure
    }

    private suspend fun confirmsAuthFailure(session: AuthSession): Boolean = try {
        api.queue(session)
        false
    } catch (error: SyncCallException) {
        error.failure == SyncFailure.AUTH
    }

    private suspend fun backoffMs(aggregate: String, retryAfterSeconds: Long?): Long {
        retryAfterSeconds?.let { return it * 1_000 }
        val exponent = repository.attempts(aggregate).coerceIn(0, 6)
        val base = min(MAX_BACKOFF_MS, INITIAL_BACKOFF_MS shl exponent)
        val jitter = (base * 0.2 * (random.nextDouble() * 2 - 1)).toLong()
        return base + jitter
    }

    private fun deleted() = SyncCallException(SyncFailure.PERMANENT, 404, EPISODE_DELETED)

    private class AuthStop : Exception()

    /** PinePods 0.9.1 introduced EpisodeIDAliases; an unknown version is treated as able to merge. */
    internal fun mergesIds(version: String?): Boolean = serverAtLeast(version, 9, 1) ?: true

    companion object {
        /** When the server's settings and version were read in this run of the app. */
        @Volatile
        private var serverSettingsReadAt: Long? = null
        private const val SETTINGS_FRESH_MS = 60L * 60 * 1_000
        private const val HIDDEN_READ_EVERY_MS = 60_000L

        const val QUEUE = "queue"
        const val INBOX = "inbox"

        /** The server takes at most 5000 episodes at a time. */
        private const val INBOX_CHUNK = 1_000

        /** The lock of everything that hides or dismisses episodes: the label, its rename and the inbox. */
        private const val DISMISSALS = "dismissals"
        private const val HIDDEN_LABEL_RENAME = "hidden label"
        private const val LABEL_CHUNK = 500
        private const val LABEL_GONE = "Label not found"
        private val EPISODE_GONE = Regex("Episode \\d+ not found")
        private const val DOWNLOAD_IDS_CHECK = "download-ids-merged:"
        private const val MISSING_ON_SERVER = "queue-missing:"

        /** How long an add must stay missing before it counts as deleted: past a server hiccup. */
        internal const val MISSING_CONFIRM_AFTER_MS = 5L * 60 * 1_000
        private const val REFUSED_BY_SERVER = "queue-refused:"
        internal const val REFUSED_GIVE_UP_AFTER_MS = 30L * 60 * 1_000
        private const val STAMP_STALE_AFTER_MS = 24L * 60 * 60 * 1_000
        const val QUEUE_REFUSED = "QUEUE_REFUSED"
        private const val DOWNLOAD_IDS_PER_PASS = 8
        private const val DOWNLOAD_ID_ATTEMPTS = 3
        const val CONFLICT_AHEAD = "CONFLICT_AHEAD"
        const val EPISODE_DELETED = "EPISODE_DELETED"
        const val COMPLETE_NOT_APPLIED = "COMPLETE_NOT_APPLIED"
        private const val MAX_QUEUE_ATTEMPTS = 3
        private const val PERMANENT_ATTEMPTS = 3
        private const val INITIAL_BACKOFF_MS = 5_000L
        private const val MAX_BACKOFF_MS = 5 * 60_000L
        private const val AHEAD_TOLERANCE_S = 15L

        private const val OWN_PLACES = 3

        /** The server compares whole seconds. */
        private const val DATE_STEP_MS = 1_000L

        /** `rewind_phase`: the reset is confirmed, or it left and the answer has not come. */
        private const val RESET_DONE = 1
        private const val RESET_SENT = 2

        /** Three polls of steady playback; longer without a report is an outage. */
        private const val TRUSTED_LISTENED_MS = 90_000L
    }
}
