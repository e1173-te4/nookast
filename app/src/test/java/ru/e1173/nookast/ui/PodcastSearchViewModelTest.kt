package ru.e1173.nookast.ui

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.data.ServerOptions
import ru.e1173.nookast.data.remote.FoundPodcast
import ru.e1173.nookast.data.remote.PodcastSearchClient

/** A server with `search_enabled = false` (BL-067): no name goes out, a feed link still works. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PodcastSearchViewModelTest {
    private val server = MockWebServer()
    private val asked = CopyOnWriteArrayList<String>()
    private val session by lazy { AuthSession(server.url("/").toString(), 2, "key") }

    @Volatile private var config = "{}"

    @Volatile private var refusal = ""

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                asked += path
                val body = when (path) {
                    "/api/data/config" -> config
                    "/api/data/proxy_search" -> return MockResponse.Builder().code(503).body(refusal).build()
                    "/apple" -> """{"results":[{"collectionName":"Found","feedUrl":"https://a.example/rss"}]}"""
                    else -> "{}"
                }
                return MockResponse.Builder().code(200).body(body).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun viewModel(): PodcastSearchViewModel {
        val application = ApplicationProvider.getApplicationContext<Application>()
        return PodcastSearchViewModel(
            application,
            PodcastSearchClient(appleSearchUrl = server.url("/apple").toString()),
            ServerOptions(application),
            session = { session },
        ).also { it.refreshOptions() }
    }

    /** Runs the main thread until [condition]; the clients answer on their own threads. */
    private fun until(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            assertTrue(what, System.nanoTime() < deadline)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(5)
        }
    }

    @Test
    fun `a name typed before the server answered is searched nowhere`() {
        config = """{"search_enabled":false}"""
        val model = viewModel()
        model.setQuery("daily news")
        until("the option is read") { !model.state.value.searchEnabled }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals(listOf("/api/data/config"), asked)
        assertFalse(model.state.value.searching)
    }

    @Test
    fun `a search turned off between two visits does not go to Apple`() {
        val model = viewModel()
        until("the option is read") { "/api/data/config" in asked }
        config = """{"search_enabled":false}"""
        refusal = """{"error":"Service unavailable","message":"Search is turned off on this server","status_code":503}"""
        model.setQuery("daily news")
        until("the refusal is understood") { !model.state.value.searchEnabled }
        assertEquals(listOf("/api/data/config", "/api/data/proxy_search", "/api/data/config"), asked)
        config = "{}"
        model.refreshOptions()
        until("the next visit reads the option") { model.state.value.searchEnabled }
    }

    @Test
    fun `a feed is still added by its link`() {
        config = """{"search_enabled":false}"""
        val model = viewModel()
        until("the option is read") { !model.state.value.searchEnabled }
        val link = "https://a.example/rss"
        model.setQuery(link)
        assertEquals(link, PodcastSearchViewModel.feedLink(model.state.value.query))
        var added = 0
        model.add(FoundPodcast(title = "a.example", author = link, artworkUrl = "", feedUrl = link)) { added++ }
        until("added") { added == 1 }
        assertEquals(listOf("/api/data/config", "/api/data/add_podcast"), asked)
    }

    @Test
    fun `a server without the option searches as before`() {
        val model = viewModel()
        model.setQuery("daily news")
        until("found") { model.state.value.results.isNotEmpty() }
        assertTrue(model.state.value.searchEnabled)
        assertEquals(listOf("/api/data/config", "/api/data/proxy_search", "/apple"), asked)
    }
}
