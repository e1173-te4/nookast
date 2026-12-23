package ru.e1173.nookast.testing

import android.content.Context
import androidx.room.Room
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.core.sync.HiddenEpisodeUndo
import ru.e1173.nookast.core.sync.PinePodsSyncApi
import ru.e1173.nookast.core.sync.PlaybackSessions
import ru.e1173.nookast.core.sync.ProgressIntent
import ru.e1173.nookast.core.sync.QueueAnchor
import ru.e1173.nookast.core.sync.QueueIntent
import ru.e1173.nookast.core.sync.SyncClock
import ru.e1173.nookast.core.sync.SyncEngine
import ru.e1173.nookast.core.sync.SyncFailure
import ru.e1173.nookast.core.sync.SyncMarks
import ru.e1173.nookast.core.sync.SyncReport
import ru.e1173.nookast.core.sync.SyncRepository
import ru.e1173.nookast.data.local.SavedEpisodeOutboxEntity
import ru.e1173.nookast.data.local.SyncDatabase
import ru.e1173.nookast.data.local.SyncStore
import ru.e1173.nookast.sync.ProgressCause
import kotlinx.coroutines.flow.first
import kotlin.random.Random

/**
 * One client device in a scenario test: its own in-memory Room v8 and the synchronization engine
 * of docs/SYNC.md (SyncRepository + SyncEngine), talking to a shared [FakePinePodsServer].
 *
 * Speaks in user-level operations. Time is virtual and one for the server and all its devices:
 * moving [elapsedMs] on lets it pass for everybody, setting [wallMs] only changes this device's date.
 */
class SyncDevice(
    context: Context,
    private val server: FakePinePodsServer,
    val name: String,
    /** Mutable so a scenario can sign in to another account on the same database (§10.3). */
    var session: AuthSession = server.session(),
    private val hiddenReadEveryMs: Long = 0,
) : AutoCloseable {
    val database: SyncDatabase = Room.inMemoryDatabaseBuilder(context, SyncDatabase::class.java)
        .allowMainThreadQueries()
        .build()

    private var bootedAtMs = -1_000_000L
    private var dateOffsetMs = 1_793_000_000_000L
    var elapsedMs: Long
        get() = server.timeMs - bootedAtMs
        set(value) {
            server.timeMs += value - elapsedMs
        }
    var wallMs: Long
        get() = server.timeMs + dateOffsetMs
        set(value) {
            dateOffsetMs = value - server.timeMs
        }
    var bootCount: Int = 1
        private set

    /** The device restarts: a new process, and the clock since boot starts from zero. */
    fun reboot() {
        bootCount++
        bootedAtMs = server.timeMs
        restartEngine()
    }

    fun wait(seconds: Int) {
        elapsedMs += seconds * 1_000L
    }

    /** Playback session currently engaged on this device (§5.2); null when nothing plays. */
    var activeSession: String? = "$name-session-1"

    /** Whether sound comes out of this device now; a pause keeps [activeSession] (§5.2). */
    var playing: Boolean = true
        set(value) {
            if (value && !field) soundRun++
            field = value
        }
    private var soundRun = 1

    private val clock = object : SyncClock {
        override fun elapsedRealtimeMs() = elapsedMs
        override fun wallTimeMs() = wallMs
        override fun bootCount() = bootCount
    }
    val repository = SyncRepository(database, clock) { soundRun.takeIf { playing } }

    /** Every merge the engine reported to the app (downloads follow it). */
    val merges = mutableListOf<Map<Int, Int>>()

    /** Finished downloads on this device; they follow a merge like the real download store. */
    val downloads = mutableSetOf<Int>()

    /** One-off checks done on this device; survives [restartEngine] like the app's preferences. */
    val marks = SyncMarks.InMemory()

    var engine = newEngine()
        private set

    private fun newEngine() = SyncEngine(
        repository = repository,
        api = PinePodsSyncApi(),
        session = { session },
        activeSession = { activeSession },
        soundRun = { soundRun.takeIf { playing } },
        random = Random(1),
        onEpisodeIdsMerged = { aliases ->
            merges += aliases
            aliases.forEach { (old, new) -> if (downloads.remove(old)) downloads += new }
        },
        deviceDownloadIds = { downloads.toList() },
        marks = marks,
        hiddenReadEveryMs = hiddenReadEveryMs,
    )

    /** A new process: in-memory engine state is lost, Room and [marks] stay. */
    fun restartEngine() {
        engine = newEngine()
    }

    // --- Playback progress ---

    suspend fun progress(episodeId: Int, seconds: Int, cause: ProgressCause, durationSeconds: Int = 3_600) {
        val positionMs = seconds * 1_000L
        val durationMs = durationSeconds * 1_000L
        val sessionId = activeSession ?: "$name-detached"
        when (cause) {
            ProgressCause.COMPLETE -> complete(episodeId, durationSeconds)
            ProgressCause.UNCOMPLETE -> repository.recordProgress(episodeId, ProgressIntent.Uncomplete)
            ProgressCause.SEEK -> {
                val current = repository.progress(episodeId)?.positionMs ?: 0
                val intent = if (positionMs < current) {
                    ProgressIntent.Rewind(positionMs, durationMs, sessionId)
                } else {
                    // As SyncStore does through PlaybackSessions.forSeek.
                    ProgressIntent.Passive(positionMs, durationMs, if (playing) sessionId else PlaybackSessions.seekOf(sessionId))
                }
                repository.recordProgress(episodeId, intent)
            }
            else -> repository.recordProgress(episodeId, ProgressIntent.Passive(positionMs, durationMs, sessionId))
        }
    }

    suspend fun listen(episodeId: Int, fromSeconds: Int, toSeconds: Int, everySeconds: Int = 5) {
        var position = fromSeconds
        while (position <= toSeconds) {
            progress(episodeId, position, ProgressCause.PERIODIC)
            position += everySeconds
        }
    }

    /** Like [listen], but every report comes after the time it took to play. */
    suspend fun play(episodeId: Int, fromSeconds: Int, toSeconds: Int, everySeconds: Int = 5) {
        progress(episodeId, fromSeconds, ProgressCause.PERIODIC)
        for (position in (fromSeconds + everySeconds)..toSeconds step everySeconds) {
            wait(everySeconds)
            progress(episodeId, position, ProgressCause.PERIODIC)
        }
    }

    suspend fun complete(episodeId: Int, durationSeconds: Int = 3_600) =
        repository.complete(episodeId, durationSeconds * 1_000L, activeSession)

    /** Opening an episode in the player does a control read (docs/SYNC.md §5.10). */
    suspend fun open(episodeId: Int) {
        val ticket = repository.reserveTicket()
        PinePodsSyncApi().episode(session, episodeId)?.let { repository.observeProgress(ticket, it) }
    }

    /** Resume position as the player would use it (§5.9). Played episodes start from 0. */
    suspend fun resumeSeconds(episodeId: Int): Long {
        val state = repository.progress(episodeId) ?: return 0
        return if (state.completed) 0 else state.positionMs / 1_000
    }

    // --- Queue ---

    suspend fun add(episodeId: Int, index: Int? = null) = repository.addQueueIntent { counter, op, local ->
        QueueIntent.Add(episodeId, anchorFor(local - episodeId, index), counter, op)
    }

    suspend fun remove(episodeId: Int) = repository.addQueueIntent { counter, op, _ ->
        QueueIntent.Remove(episodeId, counter, op)
    }

    suspend fun move(episodeId: Int, index: Int) = repository.addQueueIntent { counter, op, local ->
        QueueIntent.Move(episodeId, anchorFor(local - episodeId, index), counter, op)
    }

    suspend fun clear() = repository.addQueueIntent { counter, op, local ->
        QueueIntent.Clear(local.toSet(), counter, op)
    }

    // --- «Not listening» (BL-071) ---

    suspend fun hide(episodeId: Int) = repository.hideEpisode(episodeId)

    suspend fun hideAll(episodeIds: List<Int>) = repository.hideEpisodes(episodeIds)

    suspend fun undoHide(undos: List<ru.e1173.nookast.core.sync.HiddenEpisodeUndo>) = repository.undoHide(undos)

    suspend fun undoHide(hidden: HiddenEpisodeUndo) = repository.undoHide(hidden)

    suspend fun unhide(episodeId: Int) = repository.unhideEpisode(episodeId)

    suspend fun chooseLabel(text: String, renameOld: Boolean) = repository.chooseHiddenLabel(text, renameOld)

    suspend fun labelName(): String? = repository.hiddenLabel()?.name

    suspend fun hiddenIds(): Set<Int> = repository.hiddenIds()

    /** The labels the lists show, by episode. */
    suspend fun shownLabels() = repository.observeEpisodeLabels().first()

    suspend fun pendingHidden(): Int = repository.pendingHiddenCount()

    /** UI drops index into an anchor: first, after the item above, or last (§6.1). */
    private fun anchorFor(others: List<Int>, index: Int?): QueueAnchor = when {
        index == null -> QueueAnchor.LAST
        index <= 0 -> QueueAnchor.FIRST
        index > others.size -> QueueAnchor.LAST
        else -> QueueAnchor.after(others[index - 1])
    }

    suspend fun localQueue(): List<Int> = repository.localQueue()

    suspend fun pendingCount(): Int =
        repository.dirtyProgress(Int.MAX_VALUE).size + repository.queueIntents().size

    // --- Inbox (BL-070) ---

    /** What the Feed shows under «Inbox». */
    suspend fun inbox(): List<Int> = repository.inbox.visible()

    suspend fun refreshInbox(): SyncFailure? = engine.refreshInbox()

    suspend fun save(episodeId: Int, saved: Boolean = true) =
        SyncStore(database).stageSavedEpisode(SavedEpisodeOutboxEntity(episodeId, saved, sequence = 0, createdAtEpochMs = 1))

    // --- Synchronization ---

    suspend fun sync(): SyncReport = engine.syncNow()

    /** Several passes with backoff time passing, as the app would over a few minutes. */
    suspend fun syncRepeatedly(rounds: Int = 5): SyncReport {
        var last = sync()
        repeat(rounds - 1) {
            elapsedMs += 6 * 60_000L
            last = sync()
        }
        return last
    }

    override fun close() = database.close()
}
