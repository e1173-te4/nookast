package ru.e1173.nookast.core.sync

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.testing.FakePinePodsServer
import ru.e1173.nookast.testing.FakePinePodsServer.Fault

/** Reading the inbox of PinePods 0.9.3 (aea1609, rust-api/src/handlers/inbox.rs). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class InboxApiTest {
    private lateinit var server: FakePinePodsServer
    private val api = PinePodsSyncApi()

    @Before
    fun setUp() {
        server = FakePinePodsServer().start()
        server.version = "0.9.3"
    }

    @After
    fun tearDown() = server.close()

    private fun ids() = api.inbox(server.session()).map { it.episodeId }

    @Test
    fun `a long inbox is read to the end`() {
        (1..450).forEach { server.addEpisode(it) }
        assertEquals((450 downTo 1).toList(), ids())
        assertEquals(3, server.callsTo(PATH).size)
    }

    @Test
    fun `a lost page fails the whole reading`() {
        (1..250).forEach { server.addEpisode(it) }
        server.failNext(PATH, Fault.Delay(0), Fault.Status(503))
        val error = assertThrows(SyncCallException::class.java) { ids() }
        assertEquals(SyncFailure.TRANSIENT, error.failure)
    }

    @Test
    fun `a video with an episode's number does not take its place`() {
        server.addEpisode(5)
        server.addInboxVideo(5)
        server.addInboxVideo(6)
        assertEquals(listOf(5), ids())
        assertEquals("Episode 5", api.inbox(server.session()).single().entry.episodeTitle)
    }

    @Test
    fun `an empty inbox is an answer, a page without the list is not`() {
        assertEquals(emptyList<Int>(), ids())
        server.failNext(PATH, Fault.Status(200, "{}", "application/json"))
        assertEquals(SyncFailure.PROTOCOL, assertThrows(SyncCallException::class.java) { ids() }.failure)
    }

    @Test
    fun `a podcast is kept out and let back`() {
        server.addEpisode(1, podcastId = 4)
        val session = server.session()
        assertTrue(api.podcastInbox(session, 4))
        api.setPodcastInbox(session, 4, false)
        assertFalse(api.podcastInbox(session, 4))
        assertEquals(emptyList<Int>(), ids())
        api.setPodcastInbox(session, 4, true)
        assertEquals(listOf(1), ids())
        assertEquals(404, assertThrows(SyncCallException::class.java) { api.podcastInbox(session, 5) }.httpCode)
    }

    private companion object {
        const val PATH = "/api/data/inbox"
    }
}
