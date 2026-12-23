package ru.e1173.nookast.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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
import ru.e1173.nookast.data.local.SyncDatabase
import ru.e1173.nookast.data.local.SyncStore
import ru.e1173.nookast.data.remote.PodcastCountDisplay
import ru.e1173.nookast.player.ArtworkBitmapRepository
import ru.e1173.nookast.sync.ProgressCause
import ru.e1173.nookast.sync.ProgressMutation

/** The numbers of the podcast tiles (BL-066): the server's unplayed count on 0.9.3, the app's own on 0.9.2. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LibraryRefresherCountsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = MockWebServer()
    private val asked = CopyOnWriteArrayList<String>()
    private val session by lazy { AuthSession(server.url("/").toString(), 2, "key") }
    private lateinit var database: SyncDatabase

    /** The body of `get_podcast_count_display`; null: 404, as on 0.9.2. */
    @Volatile private var display: String? = null

    @Volatile private var countsFail = false

    /** Four episodes, one played by the episode list; the server counts two unplayed (a video among them, say). */
    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, SyncDatabase::class.java).allowMainThreadQueries().build()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                asked += path
                val pod = """"podcastid":7,"podcastname":"A","episodecount":4,"feedurl":"","author":"B""""
                val body = when (path) {
                    "/api/data/config" -> "{}"
                    "/api/data/get_podcast_count_display/2" -> display
                    "/api/data/return_pods_extra/2" -> """{"pods":[{$pod,"episodes_played":0}]}"""
                    "/api/data/return_pods/2" -> if (countsFail) null else """{"pods":[{$pod,"unplayed_count":2}]}"""
                    "/api/data/get_podcast_details" -> """{"details":{"podcastname":"A","episodecount":4}}"""
                    "/api/data/podcast_episodes" -> (1..4).joinToString(",", """{"episodes":[""", "]}") { id ->
                        """{"episodeid":$id,"episodetitle":"E$id","episodepubdate":"2026-12-0${id}T10:00:00","completed":${id == 1}}"""
                    }
                    else -> null
                }
                return if (body == null) MockResponse.Builder().code(404).build() else MockResponse.Builder().code(200).body(body).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        database.close()
        server.close()
    }

    private val options by lazy { ServerOptions(context).also { it.show(session) } }

    /** Refreshes twice, with the full episode list and without it, and returns the unplayed number of the tile. */
    private fun unplayedAfterRefresh(): Pair<Int, Int> = runBlocking {
        val refresher = LibraryRefresher(database, ArtworkBitmapRepository(File(context.cacheDir, "covers")) { session }, options = options)
        suspend fun unplayed(): Int {
            assertTrue(refresher.refresh(session, forceRss = false))
            return database.podcastDao().getSubscriptions().single().let { it.episodeCount!! - it.episodesPlayed }
        }
        unplayed() to unplayed()
    }

    @Test
    fun `the tile shows the server's own unplayed count`() {
        display = """{"user_id":2,"display":"unplayed"}"""
        assertEquals(2 to 2, unplayedAfterRefresh())
        assertEquals(PodcastCountDisplay.UNPLAYED, options.values.value.podcastCount)
    }

    @Test
    fun `marking all played holds until the server has the marks`() = runBlocking {
        display = """{"user_id":2,"display":"unplayed"}"""
        unplayedAfterRefresh()
        val store = SyncStore(database)
        store.recordPodcastCompletion(
            podcastId = 7,
            progress = (2..4).map { ProgressMutation(it, 0, null, ProgressCause.COMPLETE, 0) },
            removals = emptyList(),
            createdAtEpochMs = 0,
        )
        assertEquals(0 to 0, unplayedAfterRefresh())
        database.openHelper.writableDatabase.execSQL("UPDATE playback_progress SET dirty = 0")
        assertEquals(2 to 2, unplayedAfterRefresh())
    }

    @Test
    fun `a failed count leaves the refresh and the app's own number alone`() {
        display = """{"user_id":2,"display":"unplayed"}"""
        countsFail = true
        assertEquals(3 to 3, unplayedAfterRefresh())
    }

    @Test
    fun `the count is not asked for when the tiles show the total`() {
        display = """{"user_id":2,"display":"total"}"""
        assertEquals(3 to 3, unplayedAfterRefresh())
        assertEquals(PodcastCountDisplay.TOTAL, options.values.value.podcastCount)
        assertFalse("/api/data/return_pods/2" in asked)
    }

    @Test
    fun `PinePods 0_9_2 has no setting and the tiles stay as they were`() {
        assertEquals(3 to 3, unplayedAfterRefresh())
        assertNull(options.values.value.podcastCount)
        assertFalse("/api/data/return_pods/2" in asked)
    }
}
