package ru.e1173.nookast.core.network

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.player.StreamReachabilityClient

/**
 * BL-038: podcast hosts such as buzzsprout answer OkHttp's default `okhttp/<version>` with 403, so the
 * player, the host probe and the prefetcher must all go out as Nookast.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DefaultUserAgentTest {
    private val host = MockWebServer()
    private val cdn = MockWebServer()

    @Before
    fun start() {
        host.start()
        cdn.start()
    }

    @After
    fun stop() {
        host.close()
        cdn.close()
    }

    @Test
    fun theAppNamesItselfAndKeepsItsVersion() {
        assertTrue(HttpClients.USER_AGENT.startsWith("Nookast/"))
        assertTrue(HttpClients.USER_AGENT.length > "Nookast/".length)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun thePlayerStreamCarriesTheAppUserAgentAcrossARedirect() {
        host.enqueue(MockResponse.Builder().code(302).addHeader("Location", cdn.url("/audio.mp3").toString()).build())
        cdn.enqueue(MockResponse.Builder().code(200).body("audio").build())

        // The same factory the player and the prefetcher build (RoutingDataSource, EpisodePrefetcher).
        val source = OkHttpDataSource.Factory(HttpClients.media).createDataSource()
        source.open(DataSpec(Uri.parse(host.url("/episodes/1.mp3").toString())))
        source.close()

        assertEquals(HttpClients.USER_AGENT, host.takeRequest().headers["User-Agent"])
        assertEquals(HttpClients.USER_AGENT, cdn.takeRequest().headers["User-Agent"])
    }

    @Test
    fun theHostProbeCarriesTheAppUserAgent() {
        host.enqueue(MockResponse.Builder().code(206).body("a").build())

        val result = StreamReachabilityClient().probe(host.url("/episodes/1.mp3").toString())

        assertTrue(result.isAvailable)
        assertEquals(HttpClients.USER_AGENT, host.takeRequest().headers["User-Agent"])
    }

    @Test
    fun aUserAgentTheCallerSetIsKept() {
        host.enqueue(MockResponse.Builder().code(200).body("ok").build())

        HttpClients.public.newCall(
            Request.Builder().url(host.url("/feed.xml")).header("User-Agent", "Custom/1").build(),
        ).execute().use { assertEquals(200, it.code) }

        assertEquals("Custom/1", host.takeRequest().headers["User-Agent"])
    }
}
