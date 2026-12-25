package ru.e1173.nookast.player

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.core.sync.AccountIdentity
import ru.e1173.nookast.core.sync.PinePodsSyncApi
import ru.e1173.nookast.testing.FakePinePodsServer

/** The place of «Add to Up Next» between the app and PinePods 0.9.3 (BL-006), through the real client. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class QueueAddPositionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = FakePinePodsServer().start().apply { version = "0.9.3" }
    private val session = server.session()
    private val account = AccountIdentity.of(session).fingerprint
    private val store = QueueAddPositionStore(context)
    private val preferences = PlaybackPreferences(context)
    private var clock = 0L

    /** Runs once inside the next call, after the server answered it and before the app knows. */
    private var during: (() -> Unit)? = null
    private val api = object : QueueAddPositionApi {
        private val real = PinePodsSyncApi()

        override fun queueAddPosition(session: AuthSession) = real.queueAddPosition(session).also { meanwhile() }

        override fun setQueueAddPosition(session: AuthSession, position: QueueAddPosition) =
            real.setQueueAddPosition(session, position).also { meanwhile() }

        private fun meanwhile() = during?.also { during = null }?.invoke()
    }
    private var sync = newProcess()

    private fun newProcess() = QueueAddPositionSync(store, api) { clock }

    private fun pass() = sync.sync(session, server.version)

    private fun later() {
        clock += 16 * 60_000L
    }

    private fun stored(position: QueueInsertionPosition) = store.choose(null, position)

    private fun reads() = server.callsTo("/api/data/get_queue_add_position/${session.userId}").size

    private fun writes() = server.callsTo("/api/data/update_queue_add_position").map { it.body?.getString("position") }

    @After
    fun tearDown() = server.close()

    // --- The one hand-over after an update ---

    @Test
    fun `an update without a choice keeps the app's own default and writes it once`() {
        store.begin(account)
        pass()
        assertEquals("top", server.queueAddPosition)
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)

        // Changed in the web app afterwards: the app follows and never writes its own again.
        server.queueAddPosition = "bottom"
        later()
        store.begin(account)
        sync = newProcess()
        pass()
        assertEquals(listOf("top"), writes())
        assertEquals(QueueInsertionPosition.LAST, preferences.manualQueuePosition)
    }

    @Test
    fun `an update with «last» stays last and needs no write`() {
        stored(QueueInsertionPosition.LAST)
        store.begin(account)
        pass()
        assertEquals("bottom", server.queueAddPosition)
        assertEquals(emptyList<String>(), writes())
        assertEquals(QueueInsertionPosition.LAST, preferences.manualQueuePosition)
    }

    @Test
    fun `«first» becomes «after current», and only for the button`() {
        stored(QueueInsertionPosition.FIRST)
        preferences.playbackStartQueuePosition = QueueInsertionPosition.FIRST
        store.begin(account)
        assertEquals(QueueInsertionPosition.FIRST, preferences.manualQueuePosition)
        pass()
        assertEquals("top", server.queueAddPosition)
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)
        assertEquals(QueueInsertionPosition.FIRST, preferences.playbackStartQueuePosition)
    }

    @Test
    fun `«top» on the server was somebody's choice and wins over the hand-over`() {
        stored(QueueInsertionPosition.LAST)
        server.queueAddPosition = "top"
        store.begin(account)
        pass()
        assertEquals("top", server.queueAddPosition)
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)
    }

    @Test
    fun `a new sign-in takes what the server has`() {
        store.begin(null)
        pass()
        assertEquals(emptyList<String>(), writes())
        assertEquals("bottom", server.queueAddPosition)
        assertEquals(QueueInsertionPosition.LAST, preferences.manualQueuePosition)
    }

    @Test
    fun `a session the first start could not read is still handed over`() {
        stored(QueueInsertionPosition.FIRST)
        // No begin(): the keystore was unavailable for a moment, then a pass came with the session.
        pass()
        assertEquals("top", server.queueAddPosition)
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)
        store.begin(null)
        assertFalse(store.handsOver(account))
    }

    @Test
    fun `a hand-over that failed or whose answer was lost is finished by the next pass`() {
        store.begin(account)
        // Not LoseRequest: the read has left an open connection, and OkHttp repeats a request dropped on it by itself.
        server.failNext("/api/data/update_queue_add_position", FakePinePodsServer.Fault.Status(502))
        pass()
        assertEquals("bottom", server.queueAddPosition)
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)
        // Not with every pass: a server that is down is left alone for a minute.
        val asked = reads()
        pass()
        assertEquals(asked, reads())
        later()
        server.failNext("/api/data/update_queue_add_position", FakePinePodsServer.Fault.LoseResponse)
        pass()
        later()
        pass()
        assertEquals("top", server.queueAddPosition)
        assertFalse(store.handsOver(account))
    }

    // --- An older server ---

    @Test
    fun `a server before 0_9_3 is not asked and gets the setting after its update`() {
        server.version = "0.9.2"
        store.begin(null)
        pass()
        store.choose(account, QueueInsertionPosition.FIRST)
        pass()
        assertEquals(0, server.calls().size)
        assertFalse(sync.hasPending(session))
        assertFalse(preferences.manualQueuePositionOnServer)
        assertEquals(QueueInsertionPosition.FIRST, preferences.manualQueuePosition)

        server.version = "0.9.3"
        pass()
        assertEquals("top", server.queueAddPosition)
        assertTrue(preferences.manualQueuePositionOnServer)
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)
    }

    @Test
    fun `the default used with an older server is handed over too`() {
        server.version = "0.9.2"
        store.begin(null)
        pass()
        server.version = "0.9.3"
        pass()
        assertEquals("top", server.queueAddPosition)
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)
    }

    @Test
    fun `an unknown version decides nothing`() {
        store.begin(account)
        sync.sync(session, null)
        assertEquals(0, server.calls().size)
        assertTrue(store.handsOver(account))
    }

    // --- Choices ---

    @Test
    fun `a wish to read again during an answer is not lost`() {
        store.begin(null)
        during = {
            server.queueAddPosition = "top"
            sync.readSoon()
        }
        pass()
        assertEquals(QueueInsertionPosition.LAST, preferences.manualQueuePosition)
        pass()
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)
    }

    @Test
    fun `an answer about an older choice leaves the newer one`() {
        store.begin(null)
        store.choose(account, QueueInsertionPosition.LAST)
        // The pass had read the older choice when the newer one was already counted.
        store.confirm(account, QueueAddPosition.TOP, store.choices)
        assertEquals(QueueAddPosition.BOTTOM, store.chosen(account))
        assertEquals(QueueInsertionPosition.LAST, preferences.manualQueuePosition)
    }

    @Test
    fun `a choice made offline works at once and arrives later`() {
        store.begin(null)
        pass()
        server.offline = true
        store.choose(account, QueueInsertionPosition.AFTER_CURRENT)
        pass()
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)
        assertTrue(sync.hasPending(session))

        server.offline = false
        sync = newProcess()
        pass()
        assertEquals("top", server.queueAddPosition)
        assertFalse(sync.hasPending(session))
    }

    @Test
    fun `a choice made while the server answers is newer than the answer`() {
        store.begin(null)
        during = { store.choose(account, QueueInsertionPosition.AFTER_CURRENT) }
        pass()
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)

        during = { store.choose(account, QueueInsertionPosition.LAST) }
        pass()
        assertEquals("top", server.queueAddPosition)
        assertEquals(QueueInsertionPosition.LAST, preferences.manualQueuePosition)
        assertTrue(sync.hasPending(session))
        pass()
        assertEquals("bottom", server.queueAddPosition)
        assertEquals(QueueInsertionPosition.LAST, preferences.manualQueuePosition)
    }

    @Test
    fun `a choice made while the app hands its setting over is sent after it`() {
        store.begin(account)
        // The first call is the read.
        during = { during = { store.choose(account, QueueInsertionPosition.LAST) } }
        pass()
        assertEquals("top", server.queueAddPosition)
        assertEquals(QueueInsertionPosition.LAST, preferences.manualQueuePosition)
        pass()
        assertEquals("bottom", server.queueAddPosition)
    }

    @Test
    fun `a refusal is not repeated with every pass, a new choice is sent at once`() {
        store.begin(null)
        pass()
        val refusal = FakePinePodsServer.Fault.Status(404)
        server.failNext("/api/data/update_queue_add_position", refusal)
        store.choose(account, QueueInsertionPosition.AFTER_CURRENT)
        repeat(3) { pass() }
        assertEquals(1, writes().size)
        assertFalse(sync.hasPending(session))
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)

        store.choose(account, QueueInsertionPosition.LAST)
        store.choose(account, QueueInsertionPosition.AFTER_CURRENT)
        pass()
        assertEquals("top", server.queueAddPosition)
    }

    @Test
    fun `an answer the app does not know changes nothing`() {
        store.begin(null)
        stored(QueueInsertionPosition.AFTER_CURRENT)
        server.queueAddPosition = "middle"
        pass()
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)
    }

    @Test
    fun `passes do not read again and again, open settings do`() {
        store.begin(null)
        repeat(5) { pass() }
        assertEquals(1, reads())
        server.queueAddPosition = "top"
        sync.readSoon()
        pass()
        assertEquals(2, reads())
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)
        later()
        pass()
        assertEquals(3, reads())
    }

    @Test
    fun `each account hands over its own place, not the one left by another`() {
        server.version = "0.9.2"
        stored(QueueInsertionPosition.LAST)
        store.begin(account)
        pass()
        FakePinePodsServer().start().use { other ->
            other.version = "0.9.2"
            val second = other.session(userId = 9)
            sync.sync(second, "0.9.2")
            store.choose(AccountIdentity.of(second).fingerprint, QueueInsertionPosition.FIRST)
            // Back on the older server each account has its own place again.
            pass()
            assertEquals(QueueInsertionPosition.LAST, preferences.manualQueuePosition)
            sync.sync(second, "0.9.2")
            assertEquals(QueueInsertionPosition.FIRST, preferences.manualQueuePosition)
        }
        server.version = "0.9.3"
        pass()
        assertEquals("bottom", server.queueAddPosition)
        assertEquals(emptyList<String>(), writes())
        assertEquals(QueueInsertionPosition.LAST, preferences.manualQueuePosition)
    }

    @Test
    fun `a choice of one account never reaches another`() {
        store.begin(null)
        pass()
        server.offline = true
        store.choose(account, QueueInsertionPosition.AFTER_CURRENT)
        pass()
        server.offline = false

        FakePinePodsServer().start().use { other ->
            other.version = "0.9.3"
            val second = other.session(userId = 9)
            sync.sync(second, "0.9.3")
            assertEquals("bottom", other.queueAddPosition)
            assertEquals(QueueInsertionPosition.LAST, preferences.manualQueuePosition)
            assertNull(store.chosen(AccountIdentity.of(second).fingerprint))
        }
        // Back in the first account its choice is still on the way.
        pass()
        assertEquals("top", server.queueAddPosition)
        assertEquals(QueueInsertionPosition.AFTER_CURRENT, preferences.manualQueuePosition)
    }
}
