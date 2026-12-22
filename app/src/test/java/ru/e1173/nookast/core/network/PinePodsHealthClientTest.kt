package ru.e1173.nookast.core.network

import android.app.Application
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.auth.LoginClient
import ru.e1173.nookast.auth.LoginError
import ru.e1173.nookast.auth.LoginFailure
import ru.e1173.nookast.core.network.PinePodsHealthClient.Companion.CHECK_PATH
import ru.e1173.nookast.core.network.PinePodsHealthClient.Companion.HEALTH_PATH

/** PP-04: no answer, PinePods with a sick database or Redis, and no such route are three different things. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PinePodsHealthClientTest {
    private val server = MockWebServer()
    private val answers = ConcurrentHashMap<String, MockResponse>()
    private val seen = CopyOnWriteArrayList<RecordedRequest>()

    // Room for a loaded machine: 300 ms was once too short for an answer that was there (18.12.2026).
    private val http = OkHttpClient.Builder().readTimeout(1_500, TimeUnit.MILLISECONDS).followRedirects(false).build()
    private val client = PinePodsHealthClient(http, patienceMs = 1_500)

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                return answers[request.url.encodedPath] ?: answer(404, "")
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun answer(code: Int, body: String) = MockResponse.Builder().code(code).body(body).build()

    private fun silent() = MockResponse.Builder().code(200).body("{}").headersDelay(5, TimeUnit.SECONDS).build()

    private fun pinePods(health: MockResponse? = null) {
        answers[CHECK_PATH] = answer(200, """{"status_code":200,"pinepods_instance":true}""")
        if (health != null) answers[HEALTH_PATH] = health
    }

    private fun health(status: String, database: Boolean, redis: Boolean) =
        answer(200, """{"status":"$status","database":$database,"redis":$redis,"timestamp":"2026-12-16T10:00:00Z"}""")

    private fun health() = client.health(server.url("/"))

    @Test
    fun `the body decides, the status code is 200 either way`() {
        pinePods(health("healthy", database = true, redis = true))
        assertEquals(ServerHealth.HEALTHY, health())
        answers[HEALTH_PATH] = health("unhealthy", database = false, redis = true)
        assertEquals(ServerHealth.DATABASE_DOWN, health())
        answers[HEALTH_PATH] = health("unhealthy", database = true, redis = false)
        assertEquals(ServerHealth.CACHE_DOWN, health())
        answers[HEALTH_PATH] = health("unhealthy", database = false, redis = false)
        assertEquals(ServerHealth.DATABASE_DOWN, health())
        assertEquals(listOf(true, true, false), listOf(ServerHealth.DATABASE_DOWN, ServerHealth.STUCK, ServerHealth.CACHE_DOWN).map { it.stopsSync })
    }

    @Test
    fun `a missing route or a strange answer claims nothing`() {
        pinePods()
        assertEquals(ServerHealth.UNKNOWN, health())
        answers[HEALTH_PATH] = answer(200, "<html></html>")
        assertEquals(ServerHealth.UNKNOWN, health())
        answers[HEALTH_PATH] = answer(200, """{"status":"healthy"}""")
        assertEquals(ServerHealth.UNKNOWN, health())
        answers[HEALTH_PATH] = MockResponse.Builder().code(302).addHeader("Location", "/login").build()
        assertEquals(ServerHealth.UNKNOWN, health())
    }

    @Test
    fun `silence is a stuck server only while the instance answers`() {
        pinePods(silent())
        assertEquals(ServerHealth.STUCK, health())
        answers[CHECK_PATH] = silent()
        assertEquals(ServerHealth.UNKNOWN, health())
        answers[HEALTH_PATH] = answer(502, "<html></html>")
        assertEquals(ServerHealth.STUCK, health())
    }

    @Test
    fun `health gets longer than the instance check`() {
        pinePods(MockResponse.Builder().code(200).body("""{"database":true,"redis":false}""").headersDelay(2, TimeUnit.SECONDS).build())
        assertEquals(ServerHealth.CACHE_DOWN, PinePodsHealthClient(http, patienceMs = 15_000).health(server.url("/")))
    }

    @Test
    fun `presence tells PinePods, another site and nothing apart, without the key`() {
        pinePods()
        assertEquals(PinePodsPresence.PINEPODS, client.presence(server.url("/")))
        answers[CHECK_PATH] = answer(200, "<html>router</html>")
        assertEquals(PinePodsPresence.OTHER, client.presence(server.url("/")))
        assertNull(seen.last().headers[HttpClients.API_KEY_HEADER])
        answers[CHECK_PATH] = answer(502, "")
        assertEquals(PinePodsPresence.SILENT, client.presence(server.url("/")))
        val gone = server.url("/")
        server.close()
        assertEquals(PinePodsPresence.SILENT, client.presence(gone))
    }

    // --- Sign-in ---

    private fun signInError(): LoginFailure = assertThrows(LoginFailure::class.java) {
        LoginClient(http, client).login(server.url("/").toString(), "user", "password")
    }

    private val keyPath = "/api/data/get_key"

    @Test
    fun `sign-in names a sick server`() {
        pinePods(health("unhealthy", database = false, redis = true))
        answers[keyPath] = answer(500, """{"error":"Database error"}""")
        assertEquals(LoginError.SERVER_SICK, signInError().reason)
        answers[keyPath] = silent()
        assertEquals(LoginError.SERVER_SICK, signInError().reason)
    }

    @Test
    fun `sign-in keeps the server's code when health has nothing to add`() {
        pinePods(health("unhealthy", database = true, redis = false))
        answers[keyPath] = answer(500, "")
        assertEquals(LoginError.SERVER_ERROR to 500, signInError().let { it.reason to it.httpCode })
        // A proxy whose PinePods is down: the address may be right.
        answers.clear()
        answers[keyPath] = answer(502, "")
        answers[CHECK_PATH] = answer(502, "")
        assertEquals(LoginError.SERVER_ERROR to 502, signInError().let { it.reason to it.httpCode })
    }

    @Test
    fun `sign-in to another site says there is no PinePods`() {
        assertEquals(LoginError.NOT_PINEPODS, signInError().reason) // 404 for everything
        answers[keyPath] = answer(200, "<html>router</html>")
        assertEquals(LoginError.NOT_PINEPODS, signInError().reason)
    }

    @Test
    fun `a restarting server is not a wrong address`() {
        answers[keyPath] = silent()
        answers[CHECK_PATH] = answer(502, "")
        assertThrows(java.io.InterruptedIOException::class.java) { LoginClient(http, client).login(server.url("/").toString(), "user", "password") }
    }

    @Test
    fun `a wrong password asks nothing else`() {
        pinePods(health("unhealthy", database = false, redis = true))
        answers[keyPath] = answer(401, "")
        assertEquals(LoginError.WRONG_CREDENTIALS, signInError().reason)
        assertEquals(1, seen.size)
    }
}
