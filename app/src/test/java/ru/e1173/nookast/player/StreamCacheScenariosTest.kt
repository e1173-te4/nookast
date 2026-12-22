package ru.e1173.nookast.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The episode cache scenarios from the wish of 22.11.2026: an episode that is cached is never
 * fetched again, whatever the URL, a restart or a switch away and back; a seek fetches only what is
 * missing; an unreachable host hands over to PinePods at once.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class StreamCacheScenariosTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var directory: File
    private lateinit var cache: SimpleCache
    private val episode = ByteArray(300_000) { (it % 251).toByte() }
    private val upstream = CountingUpstream(episode)

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("stream-cache").toFile()
        cache = newCache()
    }

    @After
    fun tearDown() {
        ru.e1173.nookast.core.errors.bestEffort { cache.release() }
        directory.deleteRecursively()
    }

    private fun newCache() = SimpleCache(directory, LeastRecentlyUsedCacheEvictor(Long.MAX_VALUE), StandaloneDatabaseProvider(context))

    private fun read(url: String, key: String?, position: Long = 0, length: Long = C.LENGTH_UNSET.toLong(), flags: Int = 0): ByteArray {
        val source = EpisodeStreamCache.playbackFactory(cache, upstream).createDataSource()
        val spec = DataSpec.Builder().setUri(url).setKey(key).setPosition(position).setLength(length).setFlags(flags).build()
        source.open(spec)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        try {
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, read)
            }
        } finally {
            source.close()
        }
        return out.toByteArray()
    }

    private val serverUrl = "https://pinepods.example"
    private val hostKey = StreamCacheKeys.forUrl(42, "https://host.example/e.mp3", serverUrl)
    private val serverKey = StreamCacheKeys.key(serverUrl, 42, StreamSourceKind.SERVER_DOWNLOAD)

    @Test
    fun `fully cached episode is not fetched again after switching away and back`() {
        assertArrayEquals(episode, read("https://host.example/e.mp3", hostKey))
        upstream.opens.clear()

        read("https://host.example/other.mp3", StreamCacheKeys.forUrl(43, "https://host.example/other.mp3", serverUrl))
        upstream.opens.clear()
        assertArrayEquals(episode, read("https://host.example/e.mp3", hostKey))
        assertEquals(emptyList<Long>(), upstream.opens)
    }

    @Test
    fun `cache survives an app restart`() {
        read("https://host.example/e.mp3", hostKey)
        cache.release()
        cache = newCache()
        upstream.opens.clear()

        assertArrayEquals(episode, read("https://host.example/e.mp3", hostKey))
        assertEquals(emptyList<Long>(), upstream.opens)
    }

    @Test
    fun `a rotated token in the enclosure url keeps the cached bytes`() {
        val first = "https://host.example/e.mp3?token=a"
        val second = "https://host.example/e.mp3?token=b"
        assertEquals(StreamCacheKeys.forUrl(42, first, serverUrl), StreamCacheKeys.forUrl(42, second, serverUrl))
        read(first, StreamCacheKeys.forUrl(42, first, serverUrl))
        upstream.opens.clear()

        assertArrayEquals(episode, read(second, StreamCacheKeys.forUrl(42, second, serverUrl)))
        assertEquals(emptyList<Long>(), upstream.opens)
    }

    @Test
    fun `a replaced file or another server never inherits the cached bytes`() {
        assertNotEquals(hostKey, StreamCacheKeys.forUrl(42, "https://host.example/e-v2.mp3", serverUrl))
        assertNotEquals(hostKey, StreamCacheKeys.forUrl(42, "https://host.example/e.mp3", "https://other-pinepods.example"))
        assertEquals(serverKey, StreamCacheKeys.forUrl(42, "https://pinepods.example/api/episodes/42/download", serverUrl))
        assertEquals(null, StreamCacheKeys.forUrl(42, "file:///data/e.mp3", serverUrl))
        assertEquals(null, StreamCacheKeys.forUrl(42, "https://host.example/e.mp3", null))
        assertTrue(StreamCacheKeys.isHostKey(hostKey))
        assertFalse(StreamCacheKeys.isHostKey(serverKey))
        assertFalse(StreamCacheKeys.isHostKey("https://host.example/e.mp3"))
    }

    @Test
    fun `host and server copies are never spliced`() {
        read("https://host.example/e.mp3", hostKey)
        upstream.opens.clear()

        read("https://pinepods.example/api/episodes/42/download", serverKey)
        assertEquals(listOf(0L), upstream.opens)
        assertNotEquals(hostKey, serverKey)
    }

    @Test
    fun `a seek into the middle fetches only the missing part`() {
        read("https://pinepods.example/api/episodes/42/download", serverKey, length = 100_000)
        upstream.opens.clear()

        val tail = read("https://pinepods.example/api/episodes/42/download", serverKey, position = 200_000)
        assertArrayEquals(episode.copyOfRange(200_000, episode.size), tail)
        assertEquals(listOf(200_000L), upstream.opens)

        upstream.opens.clear()
        read("https://pinepods.example/api/episodes/42/download", serverKey, position = 0, length = 100_000)
        read("https://pinepods.example/api/episodes/42/download", serverKey, position = 250_000)
        assertEquals(emptyList<Long>(), upstream.opens)
    }

    @Test
    fun `a stream without a length is not cached, as the player asks`() {
        // ProgressiveMediaPeriod sets this flag on every request (Media3 1.11.1): a server that sends
        // no Content-Length gets the episode fetched again (Q-29, known limit).
        upstream.reportLength = false
        val flags = DataSpec.FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN or DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION
        read("https://pinepods.example/api/episodes/42/download", serverKey, flags = flags)
        upstream.opens.clear()

        read("https://pinepods.example/api/episodes/42/download", serverKey, flags = flags)
        assertEquals(listOf(0L), upstream.opens)
    }

    @Test
    fun `rss-only episodes fall back to the url as key`() {
        assertEquals(null, StreamCacheKeys.key(serverUrl, -5, StreamSourceKind.HOST))
        assertEquals(null, StreamCacheKeys.key(serverUrl, 0, StreamSourceKind.HOST))
    }

    @Test
    fun `an unreachable host makes the next start go straight to the server`() {
        var now = 1_000L
        val stored = mutableMapOf<String, Long>()
        val hosts = UnreachableHosts(
            object : UnreachableHosts.Storage {
                override fun get(key: String) = stored[key] ?: 0L
                override fun put(key: String, untilMs: Long) { stored[key] = untilMs }
                override fun remove(key: String) { stored.remove(key) }
            },
            salt = "test-salt",
            now = { now },
        )
        val host = "https://blocked.example/feed/e.mp3?x=1"
        val server = "https://pinepods.example/api/episodes/42/download"
        assertEquals(host to false, startSource(host, server, hosts::isUnreachable))

        hosts.markUnreachable("https://BLOCKED.example/other.mp3")
        assertEquals(server to true, startSource(host, server, hosts::isUnreachable))
        assertFalse("no host name is stored", stored.keys.any { it.contains("blocked") })
        // Another host is not affected; no fallback means the primary is still tried.
        assertEquals("https://ok.example/e.mp3" to false, startSource("https://ok.example/e.mp3", server, hosts::isUnreachable))
        assertEquals(host to false, startSource(host, null, hosts::isUnreachable))

        now += UnreachableHosts.TTL_MS
        assertEquals(host to false, startSource(host, server, hosts::isUnreachable))

        hosts.markUnreachable(host)
        hosts.markReachable(host)
        assertEquals(host to false, startSource(host, server, hosts::isUnreachable))

        // An episode already cached from the host plays from the cache, not from the server again.
        hosts.markUnreachable(host)
        assertEquals(host to false, startSource(host, server, hosts::isUnreachable) { it == host })
        assertEquals(server to true, startSource(host, server, hosts::isUnreachable) { false })
    }

    @Test
    fun `connection failures on a source with a fallback are final at once`() {
        var validated = true
        val policy = FastFallbackLoadErrorPolicy { validated }
        val host = Uri.parse("https://host.example/e.mp3")
        val server = Uri.parse("https://pinepods.example/api/episodes/42/download")
        val spec = DataSpec(host)
        fun openError(cause: IOException) =
            HttpDataSource.HttpDataSourceException(cause, spec, androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSource.HttpDataSourceException.TYPE_OPEN)

        for (cause in listOf(ConnectException("refused"), SocketTimeoutException("connect timed out"), UnknownHostException("x"), IOException("Unexpected response code for CONNECT: 502"))) {
            assertEquals(cause.toString(), C.TIME_UNSET, policy.getRetryDelayMsFor(info(host, openError(cause))))
            assertNotEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(server, openError(cause))))
        }
        val forbidden = HttpDataSource.InvalidResponseCodeException(403, null, null, emptyMap(), spec, ByteArray(0))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(host, forbidden)))

        val midStream = HttpDataSource.HttpDataSourceException(SocketTimeoutException("read"), spec, androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, HttpDataSource.HttpDataSourceException.TYPE_READ)
        assertNotEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(host, midStream)))
        assertTrue(isConnectionFailure(openError(ConnectException())))

        // A network without internet (a tunnel) keeps the retries: nothing is known about the host.
        validated = false
        assertNotEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(host, openError(ConnectException()))))

        // Only a network failure or a region block marks the host; a missing file does not.
        assertTrue(isHostBlocked(forbidden))
        assertTrue(isHostBlocked(HttpDataSource.InvalidResponseCodeException(451, null, null, emptyMap(), spec, ByteArray(0))))
        assertFalse(isHostBlocked(HttpDataSource.InvalidResponseCodeException(404, null, null, emptyMap(), spec, ByteArray(0))))
        assertFalse(isHostBlocked(HttpDataSource.InvalidResponseCodeException(503, null, null, emptyMap(), spec, ByteArray(0))))
        assertTrue(isHostBlocked(openError(UnknownHostException("x"))))
    }

    private fun info(uri: Uri, error: IOException) = LoadErrorHandlingPolicy.LoadErrorInfo(
        LoadEventInfo(1L, DataSpec.Builder().setUri(uri).setKey(StreamCacheKeys.forUrl(42, uri.toString(), serverUrl)).build(), uri, emptyMap(), 0L, 0L, 0L),
        MediaLoadData(C.DATA_TYPE_MEDIA),
        error,
        1,
    )

    /** An upstream over [bytes] that records every open position. */
    private class CountingUpstream(private val bytes: ByteArray) : DataSource.Factory {
        val opens = mutableListOf<Long>()
        var reportLength = true

        override fun createDataSource(): DataSource = object : DataSource {
            private val delegate = ByteArrayDataSource(bytes)
            override fun addTransferListener(transferListener: TransferListener) = delegate.addTransferListener(transferListener)
            override fun open(dataSpec: DataSpec): Long {
                opens += dataSpec.position
                val length = delegate.open(dataSpec)
                return if (reportLength) length else C.LENGTH_UNSET.toLong()
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int) = delegate.read(buffer, offset, length)
            override fun getUri(): Uri? = delegate.uri
            override fun close() = delegate.close()
        }
    }
}
