package ru.e1173.nookast.player

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.core.content.edit
import java.util.concurrent.atomic.AtomicInteger
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.core.sync.AccountIdentity
import ru.e1173.nookast.core.sync.SyncCallException
import ru.e1173.nookast.core.sync.SyncFailure
import ru.e1173.nookast.core.sync.serverAtLeast

/**
 * Where «Add to Up Next» puts an episode, as PinePods 0.9.3 keeps it for the account (DEC-090): under the
 * episode playing now, or last (`models.rs`, `QueueAddPosition`). The server has no place above the playing one.
 */
enum class QueueAddPosition(val wire: String, val local: QueueInsertionPosition) {
    TOP("top", QueueInsertionPosition.AFTER_CURRENT),
    BOTTOM("bottom", QueueInsertionPosition.LAST);

    companion object {
        fun fromWire(value: String?): QueueAddPosition? = entries.firstOrNull { it.wire == value }

        fun of(position: QueueInsertionPosition): QueueAddPosition =
            if (position == QueueInsertionPosition.LAST) BOTTOM else TOP
    }
}

/**
 * What this device knows about the place in the queue (BL-006). The place itself stays in
 * [PlaybackPreferences.manualQueuePosition], so adding works offline; here is only what the exchange with the
 * server needs, by account: a choice that waits for it, whether the app's own setting is still to be handed over,
 * and the place of an account that is not the current one.
 */
class QueueAddPositionStore(private val preferences: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(PlaybackPreferences.NAME, Context.MODE_PRIVATE))

    /** Counts the choices: an answer asked for before the latest one is older than it. */
    @Volatile
    var choices = 0
        private set

    val local: QueueInsertionPosition
        get() = QueueInsertionPosition.fromStoredValue(
            preferences.getString(PlaybackPreferences.KEY_MANUAL_QUEUE_POSITION, null),
            default = QueueInsertionPosition.AFTER_CURRENT,
        )

    /**
     * The first start of a version that knows the server's setting. An account already signed in was used with the
     * app's own one, which the server gets once; a later sign-in only takes what the server has.
     */
    @Synchronized
    fun begin(signedIn: String?) {
        if (started) return
        preferences.edit {
            putBoolean(STARTED, true)
            if (signedIn != null) {
                putString(STATE + signedIn, HAND_OVER)
                putString(OWNER, signedIn)
            }
        }
    }

    private val started: Boolean get() = preferences.getBoolean(STARTED, false)

    /** [account] is the current one: the place in force becomes its own, if this device has seen one. */
    @Synchronized
    fun enter(account: String) {
        val owner = preferences.getString(OWNER, null)
        if (owner == account) return
        val own = preferences.getString(PLACE + account, null)
        preferences.edit {
            if (owner != null) putString(PLACE + owner, local.name)
            if (own != null) putString(PlaybackPreferences.KEY_MANUAL_QUEUE_POSITION, own)
            remove(PLACE + account)
            putString(OWNER, account)
        }
    }

    /** The listener's choice: applies at once and waits for the server. Without an account it is only this device's. */
    @Synchronized
    fun choose(account: String?, position: QueueInsertionPosition) {
        account?.let(::enter)
        choices++
        preferences.edit {
            putString(PlaybackPreferences.KEY_MANUAL_QUEUE_POSITION, position.name)
            if (account != null) putString(CHOSEN + account, QueueAddPosition.of(position).name)
        }
    }

    fun chosen(account: String): QueueAddPosition? =
        preferences.getString(CHOSEN + account, null)?.let { name -> QueueAddPosition.entries.firstOrNull { it.name == name } }

    fun handsOver(account: String): Boolean = preferences.getString(STATE + account, null) == HAND_OVER

    /** This account's server has no such setting: the app's own one works, and a newer server will get it. */
    @Synchronized
    fun keptHere(account: String) {
        if (!served && preferences.contains(STATE + account)) return
        preferences.edit {
            remove(PlaybackPreferences.KEY_QUEUE_ADD_SERVED)
            if (!preferences.contains(STATE + account)) putString(STATE + account, HAND_OVER)
        }
    }

    /** Whether the server of the last pass keeps the setting. */
    val served: Boolean get() = preferences.getBoolean(PlaybackPreferences.KEY_QUEUE_ADD_SERVED, false)

    fun keptOnServer() {
        if (!served) preferences.edit { putBoolean(PlaybackPreferences.KEY_QUEUE_ADD_SERVED, true) }
    }

    /** The server holds [position], asked for when [choices] was [asked]; a choice made here since then stays. */
    @Synchronized
    fun adopt(account: String, position: QueueAddPosition, asked: Int): Boolean {
        if (asked != choices || chosen(account) != null) return false
        settle(account, position)
        return true
    }

    /** The server took [sent]; a newer choice made meanwhile keeps waiting. */
    @Synchronized
    fun confirm(account: String, sent: QueueAddPosition, asked: Int) {
        if (asked == choices && chosen(account) == sent) settle(account, sent)
    }

    private fun settle(account: String, position: QueueAddPosition) = preferences.edit {
        putString(PlaybackPreferences.KEY_MANUAL_QUEUE_POSITION, position.local.name)
        putString(STATE + account, KNOWN)
        remove(CHOSEN + account)
    }

    companion object {
        /** Everything here stays on the device. */
        const val PREFIX = "queue_add."
        private const val STARTED = "${PREFIX}started"
        private const val STATE = "${PREFIX}state."
        private const val CHOSEN = "${PREFIX}chosen."

        /** Whose the place in force is, and the places of the others. */
        private const val OWNER = "${PREFIX}owner"
        private const val PLACE = "${PREFIX}place."
        private const val HAND_OVER = "hand_over"
        private const val KNOWN = "known"
    }
}

/** The two server calls of the setting; [ru.e1173.nookast.core.sync.PinePodsSyncApi] makes them. */
interface QueueAddPositionApi {
    fun queueAddPosition(session: AuthSession): QueueAddPosition

    fun setQueueAddPosition(session: AuthSession, position: QueueAddPosition)
}

/** Carries the place between [store] and the server after a sync pass. Blocking: call on IO. */
class QueueAddPositionSync(
    private val store: QueueAddPositionStore,
    private val api: QueueAddPositionApi,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Mark(val account: String, val choices: Int, val untilMs: Long)

    /** Until when the last answer is good enough. */
    @Volatile
    private var read: Mark? = null

    /** Until when a server that refused is left alone; a new choice is worth asking at once. */
    @Volatile
    private var refused: Mark? = null

    /** Counts [readSoon]: an answer to an earlier question does not count for a later one. */
    private val wanted = AtomicInteger()

    /**
     * Sends the choice that waits, otherwise reads the server's value now and then. [version] is the server's: one
     * before 0.9.3 is not asked, and an unknown one decides nothing. A failure leaves everything for a later pass.
     */
    @Synchronized
    fun sync(session: AuthSession, version: String?) {
        val account = AccountIdentity.of(session).fingerprint
        // A session that the first start could not read, or not yet: this account was there before the update.
        store.begin(account)
        // Before entering: a choice made in another account since then stops this pass from deciding by its place.
        val asked = store.choices
        store.enter(account)
        val keeps = serverAtLeast(version, 9, 3) ?: return
        if (!keeps) {
            store.keptHere(account)
            read = null
            return
        }
        store.keptOnServer()
        if (refused.holds(account)) return
        val question = wanted.get()
        val chosen = store.chosen(account)
        if (chosen == null && read.holds(account)) return
        try {
            if (chosen != null) {
                api.setQueueAddPosition(session, chosen)
                store.confirm(account, chosen, asked)
            } else {
                val server = api.queueAddPosition(session)
                // «Bottom» is also what a server holds when nobody chose; «top» somebody did choose.
                val own = QueueAddPosition.of(store.local)
                val handOver = store.handsOver(account) && server == QueueAddPosition.BOTTOM && own != server && asked == store.choices
                if (handOver) api.setQueueAddPosition(session, own)
                store.adopt(account, if (handOver) own else server, asked)
            }
            refused = null
            answered(question, Mark(account, asked, now() + READ_EVERY_MS))
        } catch (error: SyncCallException) {
            if (error.failure != SyncFailure.TRANSIENT) {
                refused = Mark(account, asked, now() + REFUSAL_PAUSE_MS)
            } else if (chosen == null) {
                answered(question, Mark(account, asked, now() + FAILURE_PAUSE_MS))
            }
        }
    }

    /** The settings are open: the next pass asks the server whatever it answered before. */
    fun readSoon() {
        wanted.incrementAndGet()
        read = null
    }

    private fun answered(question: Int, mark: Mark) {
        read = mark
        if (question != wanted.get()) read = null
    }

    /** Whether a choice waits for a server that can take it. */
    fun hasPending(session: AuthSession): Boolean {
        val account = AccountIdentity.of(session).fingerprint
        return store.served && store.chosen(account) != null && !refused.holds(account)
    }

    private fun Mark?.holds(account: String): Boolean =
        this != null && this.account == account && choices == store.choices && now() < untilMs

    private companion object {
        const val READ_EVERY_MS = 15 * 60_000L
        const val REFUSAL_PAUSE_MS = 5 * 60_000L
        const val FAILURE_PAUSE_MS = 60_000L
    }
}
