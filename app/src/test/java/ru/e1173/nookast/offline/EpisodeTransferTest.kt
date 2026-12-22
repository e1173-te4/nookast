package ru.e1173.nookast.offline

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** BL-054: a stopped download goes on only in the same file, and never ends as two halves glued together. */
class EpisodeTransferTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val host = MockWebServer()
    private val first = ByteArray(200_000) { (it % 251).toByte() }
    private val second = ByteArray(200_000) { (it % 13).toByte() }
    private lateinit var destination: File
    private val part get() = File(destination.path + ".part")

    @Before
    fun start() {
        host.start()
        destination = File(folder.root, "7.mp3")
    }

    @After
    fun stop() = host.close()

    private fun run(resumable: Boolean = true, path: String = "/7.mp3"): Long = runBlocking {
        EpisodeTransfer(OkHttpClient(), Request.Builder().url(host.url(path)).build(), destination, resumable) {}.run()
    }

    private fun whole(bytes: ByteArray, etag: String? = "\"one\"") = MockResponse.Builder().code(200)
        .addHeader("Content-Type", "audio/mpeg").body(Buffer().write(bytes))
        .apply { if (etag != null) addHeader("ETag", etag) }.build()

    private fun rest(bytes: ByteArray, from: Int, total: String = bytes.size.toString()) = MockResponse.Builder().code(206)
        .addHeader("Content-Type", "audio/mpeg").addHeader("Content-Range", "bytes $from-${bytes.size - 1}/$total")
        .body(Buffer().write(bytes, from, bytes.size - from)).build()

    /** What an interrupted run leaves: [size] bytes of [first] and the record beside them. */
    private fun interrupted(size: Int, etag: String? = "\"one\"", total: Long? = first.size.toLong()) {
        part.writeBytes(first.copyOf(size))
        PartialFile(host.url("/7.mp3").toString().hashCode(), total, etag).write(File(destination.path + ".part.tag"))
    }

    @Test
    fun `a lost connection keeps the part and the next try asks only for the rest`() {
        host.enqueue(
            whole(first).newBuilder().body(Buffer().write(first, 0, 90_000)).setHeader("Content-Length", first.size).build()
                .newBuilder().onResponseEnd(mockwebserver3.SocketEffect.ShutdownConnection).build(),
        )
        assertThrows(IOException::class.java) { run() }
        assertEquals(90_000, part.length())

        host.enqueue(rest(first, 90_000))
        assertEquals(first.size.toLong(), run())
        assertArrayEquals(first, destination.readBytes())
        host.takeRequest()
        val asked = host.takeRequest()
        assertEquals("bytes=90000-", asked.headers["Range"])
        assertEquals("\"one\"", asked.headers["If-Range"])
        assertEquals("identity", asked.headers["Accept-Encoding"])
        assertEquals("nothing is left beside the file", listOf("7.mp3"), folder.root.list()!!.toList())
    }

    @Test
    fun `a replaced file is taken whole when the host answers If-Range with it`() {
        interrupted(90_000)
        host.enqueue(whole(second, "\"two\""))
        run()
        assertArrayEquals(second, destination.readBytes())
    }

    @Test
    fun `a host that ignores If-Range but reports another size starts again from zero`() {
        interrupted(90_000)
        host.enqueue(rest(second, 90_000, total = "199999"))
        host.enqueue(whole(second, "\"two\""))
        run()
        assertArrayEquals(second, destination.readBytes())
        host.takeRequest()
        assertNull(host.takeRequest().headers["Range"])
    }

    @Test
    fun `a rest that begins elsewhere is not glued on`() {
        interrupted(90_000)
        host.enqueue(rest(first, 80_000))
        host.enqueue(whole(first))
        run()
        assertArrayEquals(first, destination.readBytes())
    }

    @Test
    fun `a part nothing vouches for is dropped`() {
        interrupted(90_000, etag = null, total = null)
        host.enqueue(whole(second))
        run()
        assertNull(host.takeRequest().headers["Range"])
        assertArrayEquals(second, destination.readBytes())
    }

    @Test
    fun `a part of an older app version without a record is dropped`() {
        part.writeBytes(first.copyOf(90_000))
        host.enqueue(whole(second))
        run()
        assertNull(host.takeRequest().headers["Range"])
        assertArrayEquals(second, destination.readBytes())
    }

    @Test
    fun `a part of another address is dropped`() {
        interrupted(90_000)
        host.enqueue(whole(second))
        run(path = "/other.mp3")
        assertNull(host.takeRequest().headers["Range"])
        assertArrayEquals(second, destination.readBytes())
    }

    @Test
    fun `a range refused by the host starts again from zero`() {
        interrupted(90_000)
        host.enqueue(MockResponse.Builder().code(416).build())
        host.enqueue(whole(second))
        run()
        assertArrayEquals(second, destination.readBytes())
    }

    @Test
    fun `a finished part is only renamed`() {
        interrupted(first.size)
        assertEquals(first.size.toLong(), run())
        assertEquals(0, host.requestCount)
        assertArrayEquals(first, destination.readBytes())
    }

    @Test
    fun `PinePods cannot resume and is asked for the whole file`() {
        interrupted(90_000)
        host.enqueue(whole(first))
        run(resumable = false)
        assertNull(host.takeRequest().headers["Range"])
        assertArrayEquals(first, destination.readBytes())
        assertFalse(File(destination.path + ".part.tag").exists())
    }

    @Test
    fun `a web page is not an episode and is not asked for again`() {
        host.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/html; charset=utf-8").body("<html>").build())
        val error = assertThrows(PermanentDownloadException::class.java) { run() }
        assertEquals(DownloadRetry.GIVE_UP, retryAfter(error, attempt = 0, gainedBytes = 0))
        assertFalse(destination.exists())
    }

    @Test
    fun `new bytes earn another try, standing still does not`() {
        val lost = IOException("reset")
        assertEquals(DownloadRetry.RETRY, retryAfter(lost, attempt = 40, gainedBytes = 5_000_000))
        assertEquals(DownloadRetry.RETRY, retryAfter(lost, attempt = 4, gainedBytes = 0))
        assertEquals(DownloadRetry.GIVE_UP, retryAfter(lost, attempt = 5, gainedBytes = 0))
        assertEquals(DownloadRetry.GIVE_UP, retryAfter(java.net.UnknownHostException("x"), attempt = 0, gainedBytes = 0))
        assertEquals(DownloadRetry.GIVE_UP, retryAfter(IllegalStateException("bug"), attempt = 0, gainedBytes = 0))
    }

    @Test
    fun `a source without resume may not start over for ever`() {
        assertTrue(mayStart(attempt = 4, resumable = false, gained = null))
        assertFalse(mayStart(attempt = 5, resumable = false, gained = true))
        assertTrue(mayStart(attempt = 50, resumable = true, gained = true))
        assertTrue("nothing was fetched, nothing is wasted", mayStart(attempt = 50, resumable = true, gained = null))
        assertFalse(mayStart(attempt = 5, resumable = true, gained = false))
    }

    /** The host ignores `Range`: every run brings the same first bytes. */
    @Test
    fun `runs that start over and get no further are not a gain`() {
        val big = ByteArray(700_000)
        fun cut(size: Int) = host.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg")
                .body(Buffer().write(big, 0, size)).setHeader("Content-Length", big.size)
                .onResponseEnd(mockwebserver3.SocketEffect.ShutdownConnection).build(),
        )
        assertNull(EpisodeTransfer.gained(destination))
        cut(400_000)
        assertThrows(IOException::class.java) { run() }
        assertEquals(true, EpisodeTransfer.gained(destination))
        cut(400_000)
        assertThrows(IOException::class.java) { run() }
        assertEquals(false, EpisodeTransfer.gained(destination))
    }

    /** The old job hears from the server only after the new one started: the file belongs to the new one. */
    @Test
    fun `a cancelled download does not touch the file of the next one`() = runBlocking {
        host.enqueue(whole(second).newBuilder().headersDelay(20, TimeUnit.SECONDS).build())
        host.enqueue(whole(first))
        fun transfer() = EpisodeTransfer(OkHttpClient(), Request.Builder().url(host.url("/7.mp3")).build(), destination, true) {}
        val startedAt = System.nanoTime()
        val old = launch(Dispatchers.IO) { transfer().run() }
        withContext(Dispatchers.IO) { host.takeRequest() }
        old.cancel()
        assertEquals(first.size.toLong(), withContext(Dispatchers.IO) { transfer().run() })
        old.join()
        assertArrayEquals(first, destination.readBytes())
        assertEquals(listOf("7.mp3"), folder.root.list()!!.toList())
        assertTrue("the cancelled call is closed, not waited for", System.nanoTime() - startedAt < 10_000_000_000)
    }
}
