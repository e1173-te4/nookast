package ru.e1173.nookast.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ru.e1173.nookast.ui.SourceState
import ru.e1173.nookast.ui.sourceState
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.math.min

/**
 * BL-012: the pill says the host answered only when bytes came over the network. A start from the
 * partly cached beginning (DEC-077) is READY from disk and proves nothing about the host; a fully
 * cached episode keeps its own «In cache» state (DEC-076).
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class UpstreamTransfersScenariosTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var directory: File
    private lateinit var cache: SimpleCache
    private val episode = ByteArray(300_000) { (it % 251).toByte() }
    private val url = "https://host.example/e.mp3"
    private val next = "https://host.example/next.mp3"

    private val transfers = UpstreamTransfers()
    private var hostDown = false

    /** The production chain under the cache: resolver, then the router over network sources. */
    private val upstream = transfers.listening(
        ResolvingDataSource.Factory(
            RoutingDataSource.Factory(
                primary = { if (hostDown) DeadHost() else NetworkBytes(episode) },
                alternate = { NetworkBytes(episode) },
                useAlternate = { false },
            ),
            object : ResolvingDataSource.Resolver {
                // As the service does for PinePods' stream: the key only at request time.
                override fun resolveDataSpec(dataSpec: DataSpec): DataSpec =
                    if (dataSpec.uri.path?.endsWith("/stream") == true) {
                        dataSpec.withUri(dataSpec.uri.buildUpon().appendQueryParameter("api_key", "secret").build())
                    } else {
                        dataSpec
                    }
            },
        ),
    )

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("upstream-transfers").toFile()
        cache = SimpleCache(directory, LeastRecentlyUsedCacheEvictor(Long.MAX_VALUE), StandaloneDatabaseProvider(context))
    }

    @After
    fun tearDown() {
        ru.e1173.nookast.core.errors.bestEffort { cache.release() }
        directory.deleteRecursively()
    }

    private fun read(uri: String, position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()): Int {
        val source = EpisodeStreamCache.playbackFactory(cache, upstream).createDataSource()
        source.open(DataSpec.Builder().setUri(uri).setKey(uri).setPosition(position).setLength(length).build())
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
        return out.size()
    }

    /** The quiet prefetch: the first [bytes] land in the shared cache past this listener. */
    private fun precache(bytes: Long) {
        val source = EpisodeStreamCache.playbackFactory(cache, DataSource.Factory { ByteArrayDataSource(episode) }).createDataSource()
        // The whole file is read to its end, so the cache learns its length as the player's read does.
        val length = if (bytes >= episode.size) C.LENGTH_UNSET.toLong() else bytes
        source.open(DataSpec.Builder().setUri(url).setKey(url).setLength(length).build())
        val buffer = ByteArray(8 * 1024)
        while (source.read(buffer, 0, buffer.size) != C.RESULT_END_OF_INPUT) Unit
        source.close()
    }

    @Test
    fun `a partly cached start is not the host's answer until network bytes come`() {
        precache(100_000)

        assertEquals(100_000, read(url, length = 100_000))
        assertFalse("the cached beginning came from disk", transfers.answered(url))

        read(url, position = 100_000)
        assertTrue("the rest came over the network", transfers.answered(url))
    }

    @Test
    fun `a dead host behind a cached runway never counts as answered`() {
        precache(100_000)
        hostDown = true

        assertEquals(100_000, read(url, length = 100_000))
        assertTrue(runCatching { read(url, position = 100_000) }.isFailure)
        assertFalse(transfers.answered(url))
    }

    @Test
    fun `a fully cached episode asks no host and stays in cache`() {
        precache(episode.size.toLong())
        hostDown = true

        assertEquals(episode.size, read(url))
        assertFalse(transfers.answered(url))
        // The pill: no answer from the host, a failed probe, and yet «In cache», not «Blocked» (DEC-076).
        val s = PlaybackUiState(
            currentEpisodeId = 42,
            isPlaying = true,
            sourceAnswered = transfers.answered(url),
            streamFullyCached = true,
            probes = ConnectionProbes(origin = NodeProbe(status = ProbeStatus.FAIL)),
        )
        assertEquals(SourceState.CACHED, sourceState(s, StreamReachability.UNAVAILABLE))
    }

    @Test
    fun `bytes loaded before the screen looks still count once loading has stopped`() {
        // The player loaded ahead (next item, or a full buffer) and went quiet; the screen opens later.
        read(next, length = 50_000)
        assertTrue(transfers.answered(next))
        assertTrue("asked again with no new bytes", transfers.answered(next))
    }

    @Test
    fun `a left item or a network failure must answer anew`() {
        read(url, length = 50_000)
        transfers.forget(url)
        assertFalse("back to an item from the cache: its old bytes prove nothing", transfers.answered(url))

        read(url, position = 50_000, length = 10_000)
        assertTrue(transfers.answered(url))
        assertTrue(UpstreamTransfers.isNetworkError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertFalse("a decoder error keeps the answer", UpstreamTransfers.isNetworkError(PlaybackException.ERROR_CODE_DECODING_FAILED))
    }

    @Test
    fun `moving between items keeps only the current and the next answer`() {
        val dropped = "https://host.example/dropped.mp3"
        read(url, length = 10_000)
        read(next, length = 10_000)
        read(dropped, length = 10_000)

        // Automatic move to the next item, loaded ahead: it keeps its answer, the one left does not.
        transfers.itemChanged(previous = url, current = next, next = null, requeued = false)
        assertTrue(transfers.answered(next))
        assertFalse(transfers.answered(url))
        assertFalse("loaded ahead, then dropped from the queue", transfers.answered(dropped))

        // The same item set again (a stuck or finished start): it starts from the cache, so anew.
        transfers.itemChanged(previous = next, current = next, next = null, requeued = true)
        assertFalse(transfers.answered(next))

        // A queue edit keeps the current item's answer and the new next one's.
        // Past what is cached already, so these bytes cross the network.
        read(next, position = 10_000, length = 10_000)
        read(url, position = 10_000, length = 10_000)
        transfers.itemChanged(previous = next, current = next, next = url, requeued = false)
        assertTrue(transfers.answered(next))
        assertTrue(transfers.answered(url))

        // The player service stopped: a player restored later in the process starts with none.
        transfers.clear()
        assertFalse(transfers.answered(next))
    }

    @Test
    fun `bytes for another url do not mark the current item`() {
        read(next)
        assertFalse(transfers.answered(url))
        assertFalse(transfers.answered(null))
    }

    @Test
    fun `a local source under the listener is not a network answer`() {
        val local = transfers.listening { ByteArrayDataSource(episode) }.createDataSource()
        local.open(DataSpec(Uri.parse(url)))
        local.read(ByteArray(1024), 0, 1024)
        local.close()
        assertFalse(transfers.answered(url))
    }

    @Test
    fun `the stream key added at request time does not hide the answer`() {
        val stream = "https://pinepods.example/api/data/stream/42?user_id=1"
        read(stream)
        assertTrue(transfers.answered(stream))
    }

    /** A network source over [bytes] that reports its transfer as OkHttp does. */
    private class NetworkBytes(private val bytes: ByteArray) : BaseDataSource(true) {
        private var uri: Uri? = null
        private var position = 0
        private var remaining = 0

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            uri = dataSpec.uri
            position = dataSpec.position.toInt()
            remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) bytes.size - position else dataSpec.length.toInt()
            transferStarted(dataSpec)
            return remaining.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining == 0) return C.RESULT_END_OF_INPUT
            val count = min(length, remaining)
            System.arraycopy(bytes, position, buffer, offset, count)
            position += count
            remaining -= count
            bytesTransferred(count)
            return count
        }

        override fun getUri(): Uri? = uri

        override fun close() {
            if (uri != null) transferEnded()
            uri = null
        }
    }

    /** A host that refuses: the source says it is starting, then the open fails. */
    private class DeadHost : BaseDataSource(true) {
        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            throw IOException("connection refused")
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw IOException("not open")

        override fun getUri(): Uri? = null

        override fun close() = Unit
    }
}
