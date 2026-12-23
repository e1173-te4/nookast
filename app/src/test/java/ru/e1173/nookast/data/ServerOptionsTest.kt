package ru.e1173.nookast.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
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
import ru.e1173.nookast.data.remote.PodcastCountDisplay

/** What the server decides for the app (DEC-095), on PinePods 0.9.3 and on 0.9.2. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ServerOptionsTest {
    private val server = MockWebServer()
    private val session by lazy { AuthSession(server.url("/").toString(), 2, "key") }

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    private fun options() = ServerOptions(ApplicationProvider.getApplicationContext()).also { it.show(session) }

    private fun answer(body: String, code: Int = 200) = server.enqueue(MockResponse.Builder().code(code).body(body).build())

    @Test
    fun `the server turns the podcast search off and on`() {
        val options = options()
        answer("""{"api_url":"x","search_enabled":false,"people_enabled":true}""")
        options.refreshSearch(session)
        assertFalse(options.values.value.searchEnabled)
        assertEquals("/api/data/config", server.takeRequest().url.encodedPath)

        answer("""{"api_url":"x","search_enabled":true}""")
        options.refreshSearch(session)
        assertTrue(options.values.value.searchEnabled)
    }

    @Test
    fun `PinePods 0_9_2 has no such field and searches`() {
        val options = options()
        answer("""{"search_enabled":false}""")
        options.refreshSearch(session)
        answer("""{"api_url":"x","proxy_url":"y","proxy_host":"h","proxy_port":"8040","proxy_protocol":"http","reverse_proxy":"False","people_url":"z"}""")
        options.refreshSearch(session)
        assertTrue(options.values.value.searchEnabled)
    }

    @Test
    fun `a server that did not answer changes nothing, also after a restart`() {
        answer("""{"search_enabled":false}""")
        options().refreshSearch(session)

        val restarted = options()
        assertFalse(restarted.show(session).searchEnabled)
        answer("Bad gateway", code = 502)
        restarted.refreshSearch(session)
        answer("<html>not json</html>")
        restarted.refreshSearch(session)
        answer("Not Found", code = 404)
        restarted.refreshSearch(session)
        assertFalse(restarted.values.value.searchEnabled)
    }

    @Test
    fun `the number on the tiles follows the account and is forgotten when the server has no setting`() {
        val options = options()
        answer("""{"user_id":2,"display":"unplayed"}""")
        assertEquals(PodcastCountDisplay.UNPLAYED, options.refreshPodcastCount(session))
        assertEquals("/api/data/get_podcast_count_display/2", server.takeRequest().url.encodedPath)

        answer("Bad gateway", code = 502)
        assertEquals("a failure keeps the last answer", PodcastCountDisplay.UNPLAYED, options.refreshPodcastCount(session))
        assertNull(options.show(session.copy(userId = 3)).podcastCount)
        options.show(session)

        answer("Not Found", code = 404)
        assertNull(options.refreshPodcastCount(session))
        assertNull(options.values.value.podcastCount)
    }

    @Test
    fun `another account has its own options`() {
        val options = options()
        answer("""{"search_enabled":false}""")
        options.refreshSearch(session)
        assertTrue(options.show(session.copy(userId = 3)).searchEnabled)
        assertFalse(options.show(session).searchEnabled)
    }

    @Test
    fun `a refresh that outlives the sign-in to another account does not show the old one`() {
        val options = options()
        options.show(session.copy(userId = 3))
        answer("""{"search_enabled":false}""")
        options.refreshSearch(session)
        assertTrue(options.values.value.searchEnabled)
        assertFalse(options.show(session).searchEnabled)
    }
}
