package ru.e1173.nookast.player

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.NoSampleRenderer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import ru.e1173.nookast.app.AppGraph
import ru.e1173.nookast.core.sync.QueueAnchor
import ru.e1173.nookast.core.sync.QueueIntent
import ru.e1173.nookast.core.sync.SyncRepositories
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.local.SyncDatabase

/**
 * «Not going to listen» on the real [PlaybackViewModel] with a silent player (BL-097). Every episode here is
 * left 30 s before its end with «mark played near the end» on, so any path that forgets the
 * episode was set aside completes it.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SetAsideScenariosTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var database: SyncDatabase
    private lateinit var player: ExoPlayer
    private lateinit var viewModel: PlaybackViewModel
    private val writer = CoroutineScope(Dispatchers.IO)

    @Before
    fun setUp() {
        forgetSingletons()
        database = SyncDatabase.open(app)
        PlaybackPreferences(app).apply {
            autoMarkPlayedNearEndEnabled = true
            autoMarkPlayedRemainingMinutes = 1
        }
        player = ExoPlayer.Builder(app)
            .setRenderersFactory { _, _, _, _, _ ->
                arrayOf(
                    object : NoSampleRenderer() {
                        override fun getName() = "silent"
                        override fun isReady() = true
                        override fun isEnded() = true
                        override fun render(positionUs: Long, elapsedRealtimeUs: Long) = Unit
                    },
                )
            }
            .setMediaSourceFactory(SilentSources)
            .build()
        viewModel = PlaybackViewModel(app)
        viewModel.attach(player)
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        writer.cancel()
        player.release()
        database.close()
        forgetSingletons()
    }

    /** Both live as long as the process, but every test has files of its own. */
    private fun forgetSingletons() {
        listOf(SyncDatabase::class.java to "instance", AppGraph::class.java to "fallback").forEach { (owner, name) ->
            owner.getDeclaredField(name).apply { isAccessible = true }.set(null, null)
        }
    }

    /** Keeps the clock almost still: the offer to return lasts 8 s of it. */
    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
            Thread.sleep(1)
        }
        assertTrue(what, condition())
    }

    /** Long enough for a late write or a wrong opening to show. */
    private fun settle() = repeat(200) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        Thread.sleep(1)
    }

    private fun entry(id: Int) = QueueListEntry(
        episodeId = id,
        queuePosition = id,
        episodeTitle = "t$id",
        podcastName = null,
        artworkUrl = null,
        mediaUrl = "file:///episode$id.mp3",
        durationSeconds = DURATION_S,
        listenDurationSeconds = NEAR_END_S.toDouble(),
        completed = false,
        description = null,
        publishedAt = null,
        downloaded = false,
        refreshedAtEpochMs = null,
    )

    private fun entries(vararg ids: Int) = ids.map(::entry)

    private fun queue(vararg ids: Int) = runBlocking {
        ids.forEach { id ->
            SyncRepositories.of(database).addQueueIntent { counter, operationId, _ -> QueueIntent.Add(id, QueueAnchor.LAST, counter, operationId) }
        }
    }

    private fun currentId() = player.currentMediaItem?.mediaId?.toInt()

    private fun play(id: Int, vararg from: Int) {
        val list = entries(*from)
        viewModel.playQueue(list, list.indexOfFirst { it.episodeId == id })
        waitFor("episode $id plays") { currentId() == id && player.isPlaying }
    }

    private fun setAside(id: Int, vararg next: Int) = viewModel.setCurrentAside(entry(id), entries(*next))

    private fun progress(id: Int) = runBlocking { database.syncV8Dao().progress(id) }

    private fun hidden(id: Int) = runBlocking { SyncRepositories.of(database).hiddenChoice(id)?.hidden == true }

    private fun localQueue() = runBlocking { database.queueDao().getQueue().map { it.episodeId } }

    private fun assertKeptAside(id: Int) {
        assertTrue("hidden", hidden(id))
        val progress = progress(id)
        assertNotNull("its place is stored", progress)
        assertFalse("not played", progress!!.completed)
        assertTrue("place ${progress.positionMs}", progress.positionMs in NEAR_END_S * 1_000L until DURATION_S * 1_000L)
    }

    @Test
    fun `without setting aside the episode left near its end is marked played`() {
        queue(1, 2)
        play(1, 1, 2)
        play(2, 1, 2)
        assertEquals(true, progress(1)?.completed)
        assertEquals(listOf(2), localQueue())
    }

    @Test
    fun `set aside near its end it is not played and the next one goes on`() {
        queue(1, 2, 3)
        play(1, 1, 2, 3)
        setAside(1, 1, 2, 3)
        waitFor("the next one plays") { currentId() == 2 && player.isPlaying }
        settle()
        assertKeptAside(1)
        assertEquals(listOf(2, 3), localQueue())
        assertEquals(1, viewModel.state.value.setAside?.entry?.episodeId)
    }

    @Test
    fun `an episode opened during the write stays and the one set aside is not played`() {
        queue(1, 2, 3)
        play(1, 1, 2, 3)
        val written = CompletableDeferred<Unit>()
        val holding = CompletableDeferred<Unit>()
        writer.launch {
            database.withTransaction {
                holding.complete(Unit)
                written.await()
            }
        }
        runBlocking { holding.await() }

        setAside(1, 1, 2, 3)
        viewModel.playQueue(entries(1, 2, 3), 2)
        waitFor("the chosen episode plays") { currentId() == 3 && player.isPlaying }
        assertNull("the write still waits", viewModel.state.value.setAside)
        written.complete(Unit)

        waitFor("the offer to return") { viewModel.state.value.setAside != null }
        settle()
        assertEquals(3, currentId())
        assertTrue(player.isPlaying)
        assertEquals(1, viewModel.state.value.setAside?.entry?.episodeId)
        assertKeptAside(1)
        assertEquals(listOf(2, 3), localQueue())
    }

    @Test
    fun `with nothing to follow it stays paused and leaving it later does not mark it played`() {
        queue(1)
        play(1, 1)
        setAside(1, 1)
        waitFor("the offer to return") { viewModel.state.value.setAside != null }
        assertEquals(1, currentId())
        assertFalse(player.playWhenReady)

        play(5, 5)
        settle()
        assertKeptAside(1)
    }

    @Test
    fun `returned it plays on from its place and is an ordinary episode again`() {
        queue(1, 2)
        play(1, 1, 2)
        setAside(1, 1, 2)
        waitFor("the next one plays") { currentId() == 2 && player.isPlaying }
        viewModel.returnSetAside(entries(2))
        waitFor("it is back") { currentId() == 1 && player.isPlaying }
        assertNull(viewModel.state.value.setAside)
        assertFalse(hidden(1))
        assertEquals(listOf(1, 2), localQueue())
        assertTrue("from its place", player.currentPosition >= NEAR_END_S * 1_000L)

        play(2, 1, 2)
        assertEquals(true, progress(1)?.completed)
    }

    private object SilentSources : MediaSource.Factory {
        override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) = this

        override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) = this

        override fun getSupportedTypes() = intArrayOf(C.CONTENT_TYPE_OTHER)

        override fun createMediaSource(mediaItem: MediaItem): MediaSource =
            SilenceMediaSource.Factory().setDurationUs(DURATION_S * 1_000_000L).createMediaSource().also { it.updateMediaItem(mediaItem) }
    }

    private companion object {
        const val DURATION_S = 600
        const val NEAR_END_S = 570
    }
}
