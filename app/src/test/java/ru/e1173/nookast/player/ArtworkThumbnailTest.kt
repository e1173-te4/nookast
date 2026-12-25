package ru.e1173.nookast.player

import android.app.Application
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import coil3.size.Size
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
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
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.auth.AuthSession

/** Which file of a cover the disk cache gives and asks the server for (BL-065). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class ArtworkThumbnailTest {
    private val directory = File(ApplicationProvider.getApplicationContext<Application>().cacheDir, "covers")
    private val server = MockWebServer()
    private val widths = CopyOnWriteArrayList<String?>()
    private val session by lazy { AuthSession(server.url("/").toString(), 2, "key") }
    private val repository by lazy { ArtworkBitmapRepository(directory) { session } }

    /** 0.9.3 makes thumbnails; 0.9.2 does not know `w` and sends the original. */
    @Volatile private var thumbnails = true

    @Volatile private var online = true

    @Volatile private var cutOff = false

    /** Height to width of the cover. */
    @Volatile private var tall = 1

    /** The server waits for the cover's host in vain and answers 502, the host itself answers the app. */
    @Volatile private var proxyReaches = true

    @Before
    fun setUp() {
        directory.mkdirs()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!online) return MockResponse.Builder().code(502).build()
                val width = request.url.queryParameter("w")
                widths += width
                if (!proxyReaches && request.url.encodedPath == "/api/proxy/image") return MockResponse.Builder().code(502).build()
                val side = width?.toInt()?.takeIf { thumbnails } ?: ORIGINAL
                val bytes = image(side).let { if (cutOff) it.copyOf(it.size / 2) else it }
                return MockResponse.Builder().code(200).body(Buffer().write(bytes)).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
        server.close()
    }

    private fun image(side: Int, height: Int = side * tall): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(side, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun width(maxPx: Int, url: String = COVER): Int? = repository.cachedFile(url, maxPx)?.let { ArtworkBitmapRepository.imageBounds(it.readBytes())?.first }

    /** The file name of versions before the thumbnails. */
    private fun oldFile() = File(
        directory,
        MessageDigest.getInstance("SHA-256").digest("${session.serverUrl}\n$COVER".toByteArray())
            .joinToString("") { "%02x".format(it) } + ".image",
    )

    private fun age(file: File) = file.setLastModified(System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1_000)

    @Test
    fun `a small cover is a thumbnail, a large one is still the original`() {
        assertEquals(512, width(maxPx = 150))
        assertEquals(512, width(maxPx = 512))
        assertEquals(ORIGINAL, width(maxPx = 513))
        assertEquals("each size is fetched once", listOf("512", null), widths.toList())
        assertEquals(ORIGINAL, width(maxPx = Size.ORIGINAL.longestPx()))
        assertEquals(150, Size(150, 150).longestPx())
        assertEquals(2, widths.size)
    }

    @Test
    fun `a cover saved by an earlier version shows at every size offline, also after a week`() {
        oldFile().writeBytes(image(ORIGINAL))
        age(oldFile())
        online = false
        assertEquals(ORIGINAL, width(maxPx = 150))
        assertEquals(ORIGINAL, width(maxPx = 1_024))
    }

    @Test
    fun `offline a large cover makes do with the thumbnail`() {
        assertEquals(512, width(maxPx = 150))
        online = false
        assertEquals(512, width(maxPx = 1_024))
        assertEquals(512, width(maxPx = 150))
    }

    @Test
    fun `the thumbnail that stood in for a large cover does not stay in memory`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val loader = ArtworkImages.newLoader(context, repository)
        suspend fun show(maxPx: Int) = ArtworkImages.load(loader, repository, ArtworkImages.request(context, COVER, maxPx), COVER, maxPx)
        fun inMemory(maxPx: Int) = loader.memoryCache?.get(ArtworkImages.memoryKey(COVER, maxPx)) != null
        assertEquals(150, show(150)?.width)
        assertTrue(inMemory(150))
        online = false
        assertEquals(512, show(1_024)?.width)
        assertFalse(inMemory(1_024))
        // The network is back and the original has come.
        oldFile().writeBytes(image(ORIGINAL))
        assertEquals(1_024, show(1_024)?.width)
        assertTrue(inMemory(1_024))
        loader.shutdown()
    }

    @Test
    fun `a fresh original becomes the thumbnail without the network`() {
        oldFile().writeBytes(image(ORIGINAL))
        val savedAt = System.currentTimeMillis() - 3L * 24 * 60 * 60 * 1_000
        oldFile().setLastModified(savedAt)
        assertEquals(512, width(maxPx = 150))
        assertEquals(ORIGINAL, width(maxPx = 1_024))
        assertTrue("no request", widths.isEmpty())
        // It goes stale with the original, not a week after it was made.
        val made = repository.cachedFile(COVER, 150)!!
        assertEquals(savedAt / 1_000, made.lastModified() / 1_000)
    }

    @Test
    fun `the original that came for a row serves the large cover too`() {
        proxyReaches = false
        val host = server.url("/cover.png").newBuilder().host("127.0.0.1").build().toString()
        val proxied = server.url("/api/proxy/image").newBuilder().addQueryParameter("url", host).build().toString()
        assertEquals(ORIGINAL, width(maxPx = 150, url = proxied))
        assertEquals(ORIGINAL, width(maxPx = 1_024, url = proxied))
        assertEquals("one wait for the server, one answer of the host", listOf("512", null), widths.toList())
        assertTrue("it stays in memory", repository.hasOriginal(proxied))
    }

    @Test
    fun `the thumbnail of a tall cover is not taken for its original`() {
        tall = 2
        assertEquals(512, width(maxPx = 150))
        assertFalse(repository.hasOriginal(COVER))
        assertEquals(ORIGINAL, width(maxPx = 1_024))
        assertEquals(listOf("512", null), widths.toList())
    }

    @Test
    fun `PinePods 0_9_2 sends the original for a thumbnail and is not asked again`() {
        thumbnails = false
        assertEquals(ORIGINAL, width(maxPx = 150))
        assertEquals(ORIGINAL, width(maxPx = 150))
        assertEquals(listOf("512"), widths.toList())
    }

    @Test
    fun `the background check keeps the thumbnail the lists will show`() {
        assertTrue(repository.isUsable(COVER))
        assertEquals(512, width(maxPx = 150))
        assertEquals(listOf("512"), widths.toList())
    }

    @Test
    fun `a cut off picture is not saved`() {
        cutOff = true
        assertNull(repository.cachedFile(COVER, 150))
        assertTrue(directory.list().orEmpty().isEmpty())
    }

    @Test
    fun `nothing cached and no network gives no cover`() {
        online = false
        assertNull(repository.cachedFile(COVER, 150))
    }

    private companion object {
        const val COVER = "https://cdn.example/cover.png"
        const val ORIGINAL = 1_400
    }
}
