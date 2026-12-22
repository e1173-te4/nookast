package ru.e1173.nookast.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Q-32: opening an episode checks its host and quietly caches where it will start, so Play reads
 * from disk; a host that does not answer sends the start to PinePods without waiting.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PrefetchScenariosTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var directory: File
    private lateinit var cache: SimpleCache
    private val episode = ByteArray(3_000_000) { (it % 251).toByte() }
    private val upstream = CountingUpstream(episode)
    private val hostUrl = "https://host.example/ep.mp3"
    private val key = StreamCacheKeys.key("https://pp.example", 42, StreamSourceKind.HOST, hostUrl)!!
    private var now = 1_000L
    private val hints = ProbeHints(now = { now })
    private val reachable = mutableListOf<String>()

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("prefetch").toFile()
        cache = SimpleCache(directory, LeastRecentlyUsedCacheEvictor(Long.MAX_VALUE), StandaloneDatabaseProvider(context))
    }

    @After
    fun tearDown() {
        ru.e1173.nookast.core.errors.bestEffort { cache.release() }
        directory.deleteRecursively()
    }

    private fun prefetcher(
        answer: ProbeAnswer = ProbeAnswer(ok = true, contentLength = episode.size.toLong()),
        validated: Boolean = true,
        allowed: Boolean = true,
    ) = PrefetchCore(
        cache = { cache },
        upstream = upstream,
        probe = { answer },
        networkValidated = { validated },
        prefetchAllowed = { allowed },
        hints = hints,
        onReachable = { reachable += it },
    )

    private fun read(position: Long, length: Long): ByteArray {
        val source = EpisodeStreamCache.playbackFactory(cache, upstream).createDataSource()
        source.open(DataSpec.Builder().setUri(hostUrl).setKey(key).setPosition(position).setLength(length).build())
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

    @Test
    fun `an unstarted episode plays its first second from disk`() = runTest {
        prefetcher().warm(PrefetchTarget(hostUrl, key, durationMs = 600_000, resumeMs = 0, hasFallback = true))
        upstream.opens.clear()
        assertArrayEquals(episode.copyOfRange(0, 200_000), read(0, 200_000))
        assertTrue("no network read for the prefetched start", upstream.opens.isEmpty())
    }

    @Test
    fun `a half-listened episode is cached at its resume point and its header`() = runTest {
        // 10 minutes in a 20-minute file: the middle of it.
        prefetcher().warm(PrefetchTarget(hostUrl, key, durationMs = 1_200_000, resumeMs = 600_000, hasFallback = true))
        upstream.opens.clear()
        read(0, 64 * 1024)
        read(1_500_000, 500_000)
        assertTrue(upstream.opens.isEmpty())
        // Not the whole file: a quiet prefetch stays small.
        val cachedBytes = cache.getCachedBytes(key, 0, episode.size.toLong())
        assertTrue("cached $cachedBytes", cachedBytes <= PrefetchCore.HEAD_BYTES + PrefetchCore.WINDOW_BYTES)
    }

    @Test
    fun `no bytes on a metered network, with Data Saver or in power saving`() = runTest {
        prefetcher(allowed = false).warm(PrefetchTarget(hostUrl, key, 600_000, 0, hasFallback = true))
        assertEquals(0L, cache.getCachedBytes(key, 0, episode.size.toLong()))
        assertTrue(upstream.opens.isEmpty())
    }

    @Test
    fun `a host that does not answer starts the episode on PinePods`() = runTest {
        prefetcher(answer = ProbeAnswer(ok = false, contentLength = -1)).warm(PrefetchTarget(hostUrl, key, 600_000, 0, hasFallback = true))
        assertTrue(hints.isHinted(hostUrl))
        assertTrue(upstream.opens.isEmpty())
        val start = startSource(hostUrl, "https://pp.example/api/episodes/42/download", hints::isHinted)
        assertEquals(true, start?.second)
    }

    @Test
    fun `the hint is short and a new network forgets it`() = runTest {
        prefetcher(answer = ProbeAnswer(ok = false, contentLength = -1)).warm(PrefetchTarget(hostUrl, key, 600_000, 0, hasFallback = true))
        now += ProbeHints.TTL_MS + 1
        assertFalse(hints.isHinted(hostUrl))
        prefetcher(answer = ProbeAnswer(ok = false, contentLength = -1)).warm(PrefetchTarget(hostUrl, key, 600_000, 0, hasFallback = true))
        hints.clearAll()
        assertFalse(hints.isHinted(hostUrl))
    }

    @Test
    fun `a failed probe on an unchecked network hints nothing`() = runTest {
        prefetcher(answer = ProbeAnswer(ok = false, contentLength = -1), validated = false)
            .warm(PrefetchTarget(hostUrl, key, 600_000, 0, hasFallback = true))
        assertFalse(hints.isHinted(hostUrl))
    }

    @Test
    fun `a missing file or a slow chain is no reason to leave the host`() = runTest {
        prefetcher(answer = ProbeAnswer(ok = false, contentLength = -1, blocked = false))
            .warm(PrefetchTarget(hostUrl, key, 600_000, 0, hasFallback = true))
        assertFalse(hints.isHinted(hostUrl))
    }

    @Test
    fun `a hint belongs to one episode, not to its whole host or tracker`() = runTest {
        prefetcher(answer = ProbeAnswer(ok = false, contentLength = -1)).warm(PrefetchTarget(hostUrl, key, 600_000, 0, hasFallback = true))
        assertFalse(hints.isHinted("https://host.example/other.mp3"))
    }

    @Test
    fun `a captive portal neither clears marks nor fills the cache`() = runTest {
        val result = prefetcher(validated = false).warm(PrefetchTarget(hostUrl, key, 600_000, 0, hasFallback = true))
        assertEquals(null, result)
        assertTrue(reachable.isEmpty())
        assertTrue(upstream.opens.isEmpty())
    }

    @Test
    fun `a host that ignores the range gets no prefetch`() = runTest {
        prefetcher(answer = ProbeAnswer(ok = true, contentLength = episode.size.toLong(), partial = false))
            .warm(PrefetchTarget(hostUrl, key, 600_000, 0, hasFallback = true))
        assertTrue(upstream.opens.isEmpty())
        assertEquals(listOf(hostUrl), reachable)
    }

    @Test
    fun `an rss-only episode is never hinted to a server it does not have`() = runTest {
        prefetcher(answer = ProbeAnswer(ok = false, contentLength = -1)).warm(PrefetchTarget(hostUrl, key, 600_000, 0, hasFallback = false))
        assertFalse(hints.isHinted(hostUrl))
    }

    @Test
    fun `a host that answers clears an old mark and an old hint`() = runTest {
        hints.mark(hostUrl)
        prefetcher().warm(PrefetchTarget(hostUrl, key, 600_000, 0, hasFallback = true))
        assertFalse(hints.isHinted(hostUrl))
        assertEquals(listOf(hostUrl), reachable)
    }

    @Test
    fun `the on-demand server download is never prefetched`() = runTest {
        val download = "https://pp.example/api/episodes/42/download"
        val serverKey = StreamCacheKeys.key("https://pp.example", 42, StreamSourceKind.SERVER_DOWNLOAD)!!
        prefetcher().warm(PrefetchTarget(download, serverKey, 600_000, 0, hasFallback = false))
        assertTrue(upstream.opens.isEmpty())
    }

    @Test
    fun `byte ranges follow the resume point`() {
        assertEquals(listOf(0L to PrefetchCore.WINDOW_BYTES), prefetchRanges(-1, 600_000, 300_000))
        assertEquals(listOf(0L to PrefetchCore.WINDOW_BYTES), prefetchRanges(10_000_000, 600_000, 0))
        // Short file: never past its end.
        assertEquals(listOf(0L to 500_000L), prefetchRanges(500_000, 600_000, 300_000))
        val mid = prefetchRanges(10_000_000, 1_000_000, 500_000)
        assertEquals(0L to PrefetchCore.HEAD_BYTES, mid[0])
        assertEquals(5_000_000L - PrefetchCore.BACK_MARGIN_BYTES, mid[1].first)
        // The very end: the window stays inside the file.
        val end = prefetchRanges(10_000_000, 1_000_000, 999_000).last()
        assertEquals(10_000_000L, end.first + end.second)
    }

    @Test
    fun `the gate wants an unmetered network or the user's consent, and no saving mode`() {
        assertTrue(PrefetchGate.allowed(metered = false, dataSaver = false, powerSave = false, mobileAllowed = false))
        assertFalse(PrefetchGate.allowed(metered = true, dataSaver = false, powerSave = false, mobileAllowed = false))
        assertTrue(PrefetchGate.allowed(metered = true, dataSaver = false, powerSave = false, mobileAllowed = true))
        assertFalse(PrefetchGate.allowed(metered = true, dataSaver = true, powerSave = false, mobileAllowed = true))
        assertFalse(PrefetchGate.allowed(metered = false, dataSaver = false, powerSave = true, mobileAllowed = true))
    }

    @Test
    fun `content length comes from the probe's content range`() {
        assertEquals(1234L, contentLengthOf("bytes 0-0/1234", null))
        assertEquals(-1L, contentLengthOf("bytes 0-0/*", null))
        assertEquals(99L, contentLengthOf(null, "99"))
        assertEquals(-1L, contentLengthOf(null, null))
    }

    private class CountingUpstream(private val bytes: ByteArray) : DataSource.Factory {
        val opens = mutableListOf<Long>()

        override fun createDataSource(): DataSource = object : DataSource {
            private val delegate = ByteArrayDataSource(bytes)
            override fun addTransferListener(transferListener: TransferListener) = delegate.addTransferListener(transferListener)
            override fun open(dataSpec: DataSpec): Long {
                opens += dataSpec.position
                return delegate.open(dataSpec)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int) = delegate.read(buffer, offset, length)
            override fun getUri(): Uri? = delegate.uri
            override fun close() = delegate.close()
        }
    }
}
