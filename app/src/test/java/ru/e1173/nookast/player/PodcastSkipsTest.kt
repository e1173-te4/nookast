package ru.e1173.nookast.player

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.core.sync.AccountIdentity
import ru.e1173.nookast.core.sync.SyncCallException
import ru.e1173.nookast.core.sync.SyncFailure
import ru.e1173.nookast.testing.FakePinePodsServer

/** The skipped intro and ending of a podcast (DEC-083): the rules, the local copy and its way to the server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PodcastSkipsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = PodcastSkipStore(context)
    private lateinit var session: AuthSession
    private val account get() = AccountIdentity.of(session).fingerprint

    private class Api : PodcastSkipApi {
        var value = PodcastSkip()
        var failure: SyncFailure? = null
        val sent = mutableListOf<PodcastSkip>()
        var during: () -> Unit = {}

        override fun podcastSkip(session: AuthSession, podcastId: Int): PodcastSkip {
            failure?.let { throw SyncCallException(it) }
            val answer = value
            during()
            return answer
        }

        override fun setPodcastSkip(session: AuthSession, podcastId: Int, skip: PodcastSkip) {
            failure?.let { throw SyncCallException(it) }
            sent += skip
            value = skip
            during()
        }
    }

    private val api = Api()
    private var clock = 0L
    private val sync = PodcastSkipSync(store, api) { clock }

    @Before
    fun setUp() {
        session = FakePinePodsServer().start().use { it.session() }
    }

    @Test
    fun `an episode starts after its intro unless it was listened further`() {
        val skip = PodcastSkip(startSeconds = 30)
        assertEquals(30_000L, skip.startPosition(0, 600_000))
        assertEquals(30_000L, skip.startPosition(12_000, 600_000))
        assertEquals(90_000L, skip.startPosition(90_000, 600_000))
        // A trailer without a length in its feed would start past its own end and count as played.
        assertEquals(0L, skip.startPosition(0, null))
        assertEquals(0L, skip.startPosition(0, 0))
        assertEquals(0L, PodcastSkip().startPosition(0, 600_000))
    }

    @Test
    fun `the ending begins its length before the end`() {
        assertEquals(555_000L, PodcastSkip(endSeconds = 45).endPosition(600_000))
        assertNull(PodcastSkip(startSeconds = 45).endPosition(600_000))
        assertNull(PodcastSkip(endSeconds = 45).endPosition(null))
        assertNull(PodcastSkip(endSeconds = 45).endPosition(0))
    }

    @Test
    fun `a short episode that the skips would swallow plays whole`() {
        val skip = PodcastSkip(startSeconds = 60, endSeconds = 60)
        assertEquals(0L, skip.startPosition(0, 150_000))
        assertNull(skip.endPosition(150_000))
        assertEquals(60_000L, skip.startPosition(0, 180_000))
        assertEquals(120_000L, skip.endPosition(180_000))
    }

    @Test
    fun `a choice waits for the server and no older answer replaces it`() {
        api.failure = SyncFailure.TRANSIENT
        store.choose(account, 7, PodcastSkip(30, 15))
        sync.deliver(session)
        assertTrue(sync.hasPending(session))

        api.failure = null
        sync.refresh(session, 7)
        assertEquals(PodcastSkip(30, 15), store.get(account, 7))

        sync.deliver(session)
        assertEquals(listOf(PodcastSkip(30, 15)), api.sent)
        assertFalse(sync.hasPending(session))
        // Now the web app changes it: the next read brings that here.
        api.value = PodcastSkip(10, 0)
        sync.refresh(session, 7)
        assertEquals(PodcastSkip(10, 0), store.get(account, 7))
    }

    @Test
    fun `a choice made while a call is on its way is kept and sent`() {
        store.choose(account, 7, PodcastSkip(10, 0))
        api.during = { store.choose(account, 7, PodcastSkip(20, 0)) }
        sync.deliver(session)
        assertEquals(listOf(7), store.pending(account))

        api.during = {}
        sync.deliver(session)
        assertEquals(listOf(PodcastSkip(10, 0), PodcastSkip(20, 0)), api.sent)

        api.value = PodcastSkip()
        api.during = { store.choose(account, 7, PodcastSkip(40, 0)) }
        sync.refresh(session, 7)
        assertEquals(PodcastSkip(40, 0), store.get(account, 7))
    }

    @Test
    fun `a 404 of a restarting server does not undo the choice`() {
        api.value = PodcastSkip(10, 0)
        api.failure = SyncFailure.PERMANENT
        store.choose(account, 7, PodcastSkip(30, 0))
        repeat(5) { sync.deliver(session) }
        assertTrue(sync.hasPending(session))

        api.failure = null
        sync.refresh(session, 7)
        assertEquals(PodcastSkip(30, 0), store.get(account, 7))
        clock += 5 * 60_000L
        sync.deliver(session)
        assertEquals(listOf(PodcastSkip(30, 0)), api.sent)
        assertFalse(sync.hasPending(session))
    }

    @Test
    fun `a choice refused for good stays on the device until the server answers again`() {
        api.value = PodcastSkip(10, 0)
        api.failure = SyncFailure.PERMANENT
        store.choose(account, 7, PodcastSkip(30, 0))
        repeat(3) {
            sync.deliver(session)
            clock += 60 * 60_000L
        }
        assertFalse(sync.hasPending(session))
        assertTrue(store.refused(account, 7))

        api.failure = null
        sync.refresh(session, 7)
        assertEquals(PodcastSkip(30, 0), store.get(account, 7))
        sync.deliver(session)
        assertEquals(listOf(PodcastSkip(30, 0)), api.sent)
        assertFalse(store.refused(account, 7))
    }

    @Test
    fun `one refused podcast does not hold the others`() {
        val refusing = object : PodcastSkipApi by api {
            override fun setPodcastSkip(session: AuthSession, podcastId: Int, skip: PodcastSkip) {
                if (podcastId == 7) throw SyncCallException(SyncFailure.PROTOCOL)
                api.setPodcastSkip(session, podcastId, skip)
            }
        }
        store.choose(account, 7, PodcastSkip(30, 0))
        store.choose(account, 8, PodcastSkip(20, 0))
        PodcastSkipSync(store, refusing) { clock }.deliver(session)
        assertEquals(listOf(7), store.pending(account))
        assertEquals(listOf(PodcastSkip(20, 0)), api.sent)
    }

    @Test
    fun `an answer asked for before a choice is older even when the value came back to the same`() {
        api.value = PodcastSkip(50, 0)
        api.during = {
            api.during = {}
            store.choose(account, 7, PodcastSkip(5, 0))
            store.choose(account, 7, PodcastSkip())
            sync.deliver(session)
        }
        sync.refresh(session, 7)
        assertFalse(sync.hasPending(session))
        assertEquals(PodcastSkip(), store.get(account, 7))
    }

    @Test
    fun `steps of five, quarters of a minute while held, and an odd value lands on the grid`() {
        assertEquals(5, nextSkip(0, up = true, held = false))
        assertEquals(0, nextSkip(5, up = false, held = false))
        assertEquals(0, nextSkip(0, up = false, held = false))
        assertEquals(40, nextSkip(37, up = true, held = false))
        assertEquals(35, nextSkip(37, up = false, held = false))
        assertEquals(60, nextSkip(55, up = true, held = true))
        assertEquals(75, nextSkip(60, up = true, held = true))
        assertEquals(600, nextSkip(600, up = true, held = false))
        // A longer value from the web app is not cut by looking at it.
        assertEquals(900, nextSkip(900, up = true, held = false))
        assertEquals(895, nextSkip(900, up = false, held = false))
    }

    @Test
    fun `accounts and podcasts do not share skips and values stay in range`() {
        store.choose(account, 7, PodcastSkip(9_000, -5))
        assertEquals(PodcastSkip(PodcastSkip.MAX_SECONDS, 0), store.get(account, 7))
        assertEquals(PodcastSkip(), store.get(account, 8))
        assertEquals(PodcastSkip(), store.get("other", 7))
        assertEquals(emptyList<Int>(), store.pending("other"))
    }
}
