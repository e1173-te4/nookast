package ru.e1173.nookast.player

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.NoSampleRenderer
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** DEC-105: after an episode that was never in the queue nothing starts, and it stays in the player as finished. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FinishedInPlaceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preferences = PlaybackPreferences(context)
    private val player = ExoPlayer.Builder(context)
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
        .build()
    private val events = mutableListOf<String>()
    private var ownSeeks = 0
    private val finished = FinishedInPlace(
        player = player,
        preferences = preferences,
        complete = { events += "complete ${player.currentMediaItem?.mediaId}" },
        startOverMs = { INTRO_MS },
        ownSeek = { ownSeeks++ },
    )

    init {
        player.addListener(finished)
        // What the service writes on a stop: only an episode that is not finished here is «paused».
        player.addListener(
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!isPlaying && !finished.holdsCurrent) events += "pause ${player.currentMediaItem?.mediaId}"
                }
            },
        )
    }

    @After
    fun tearDown() {
        player.release()
        PlaybackActivity.stopsAfterEpisodeId = null
    }

    private fun source(id: Int) = SilenceMediaSource.Factory().setDurationUs(EPISODE_MS * 1_000).createMediaSource().also {
        it.updateMediaItem(MediaItem.Builder().setMediaId("$id").setUri(it.mediaItem.localConfiguration!!.uri).build())
    }

    private fun open(vararg ids: Int, queue: List<Int>) {
        player.setMediaSources(ids.map(::source))
        player.repeatMode = queueRepeatMode(ids.toList())
        finished.queueSeen(ids.first(), queue)
        player.prepare()
        player.play()
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(2)
        }
        assertTrue(what, condition())
    }

    /** Long enough for a wrong start of the next episode to show. */
    private fun goOn() = repeat(60) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        Thread.sleep(2)
    }

    private fun currentId() = player.currentMediaItem?.mediaId

    private fun playOut() {
        waitFor("finished") { finished.holdsCurrent }
        goOn()
    }

    @Test
    fun `an episode outside the queue stops at its end though the queue has more`() {
        open(99, 30, 20, queue = listOf(30, 20))
        playOut()
        assertEquals("99", currentId())
        assertFalse(player.playWhenReady)
        assertTrue("shown at its end", player.currentPosition >= EPISODE_MS - 100)
        assertEquals(3, player.mediaItemCount)
        assertEquals("one completion and no pause after it", listOf("complete 99"), events)
    }

    @Test
    fun `with an empty queue it stays too`() {
        open(99, queue = emptyList())
        playOut()
        assertEquals("99", currentId())
        assertFalse(player.playWhenReady)
        assertEquals(listOf("complete 99"), events)
    }

    @Test
    fun `an episode of the queue gives way to the next one`() {
        open(30, 20, queue = listOf(30, 20))
        waitFor("next") { currentId() == "20" }
        assertTrue(player.playWhenReady)
        assertFalse(finished.holdsCurrent)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `an episode that left the queue while it played still gives way`() {
        open(30, 20, queue = listOf(30, 20))
        finished.queueSeen(30, listOf(20))
        waitFor("next") { currentId() == "20" }
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `an episode added to the queue while it plays gives way`() {
        open(99, 30, queue = listOf(30))
        assertEquals(99, PlaybackActivity.stopsAfterEpisodeId)
        finished.queueSeen(99, listOf(99, 30))
        assertNull(PlaybackActivity.stopsAfterEpisodeId)
        waitFor("next") { currentId() == "30" }
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `the same episode opened again later is judged anew`() {
        finished.queueSeen(99, listOf(99))
        finished.queueSeen(30, listOf(30))
        finished.queueSeen(99, listOf(30))
        assertTrue(finished.stopsHere)
    }

    @Test
    fun `marked played halfway it ends here and comes back finished`() {
        open(99, 30, 20, queue = listOf(30, 20))
        waitFor("playing") { player.isPlaying }
        assertTrue(finished.finishHere())
        goOn()
        assertEquals("99", currentId())
        assertEquals(listOf("complete 99"), events)
        assertEquals(99, preferences.finishedInPlaceId)
    }

    @Test
    fun `another episode opened before the finished one is restored forgets it`() {
        preferences.finishedInPlaceId = 7
        open(99, queue = emptyList())
        waitFor("opened") { preferences.finishedInPlaceId != 7 }
        assertEquals(0, preferences.finishedInPlaceId)
    }

    @Test
    fun `Next after the end opens the queue`() {
        open(99, 30, 20, queue = listOf(30, 20))
        playOut()
        player.seekToNextMediaItem()
        assertEquals("30", currentId())
        assertFalse(finished.holdsCurrent)
        assertEquals(0, preferences.finishedInPlaceId)
        finished.queueSeen(30, listOf(30, 20))
        player.play()
        waitFor("the queue goes on") { currentId() == "20" }
    }

    @Test
    fun `Next before the end opens the queue`() {
        open(99, 30, queue = listOf(30))
        player.seekToNextMediaItem()
        assertEquals("30", currentId())
        assertTrue(player.playWhenReady)
        assertFalse(finished.stopsHere)
    }

    @Test
    fun `Play after the end plays the same episode from the start, after its intro`() {
        open(99, 30, queue = listOf(30))
        playOut()
        player.play()
        assertEquals("99", currentId())
        assertTrue(player.currentPosition < EPISODE_MS / 2)
        assertEquals(1, ownSeeks)
        assertFalse(finished.holdsCurrent)
        waitFor("plays") { player.isPlaying }
        assertEquals("99", currentId())
        playOut()
        assertEquals("99", currentId())
        // The replay's seek also writes a passive pause, which a completed episode ignores.
        assertEquals(listOf("complete 99", "complete 99"), events.filter { it.startsWith("complete") })
    }

    @Test
    fun `a headset Play after the end of a lone episode is a replay as well`() {
        open(99, queue = emptyList())
        playOut()
        assertEquals(Player.STATE_ENDED, player.playbackState)
        // What a media session does with the play button.
        Util.handlePlayButtonAction(player)
        waitFor("plays") { player.isPlaying }
        assertEquals("99", currentId())
        assertTrue("both seeks are the app's own", ownSeeks >= 1)
        assertFalse(finished.holdsCurrent)
    }

    @Test
    fun `a seek back after the end makes it an ordinary paused episode`() {
        open(99, 30, queue = listOf(30))
        playOut()
        player.seekTo(EPISODE_MS / 2)
        assertFalse(finished.holdsCurrent)
        assertEquals(0, preferences.finishedInPlaceId)
        assertEquals(0, ownSeeks)
        player.play()
        assertTrue(player.currentPosition >= EPISODE_MS / 2)
    }

    @Test
    fun `a skipped ending finishes it in place`() {
        open(99, 30, queue = listOf(30))
        waitFor("plays") { player.isPlaying }
        assertTrue(finished.finishHere())
        goOn()
        assertEquals("99", currentId())
        assertFalse(player.playWhenReady)
        assertEquals(listOf("complete 99"), events)
    }

    @Test
    fun `a skipped ending of a queued episode is not its business`() {
        open(30, 20, queue = listOf(30, 20))
        assertFalse(finished.finishHere())
        assertTrue(player.playWhenReady)
    }

    @Test
    fun `after a restart the finished episode is back and Play starts it over`() {
        open(99, 30, queue = listOf(30))
        playOut()
        val kept = preferences.finishedInPlaceId
        assertEquals(99, kept)
        // The new process: the item comes back unprepared.
        player.stop()
        player.setMediaSource(source(99), EPISODE_MS)
        assertFalse(finished.holdsCurrent)
        finished.restore()
        assertTrue(finished.holdsCurrent)
        assertEquals(99, preferences.finishedInPlaceId)
        player.prepare()
        player.play()
        assertTrue(player.currentPosition < EPISODE_MS / 2)
        waitFor("plays") { player.isPlaying }
        assertEquals("99", currentId())
    }

    private companion object {
        const val EPISODE_MS = 1_000L
        const val INTRO_MS = 100L
    }
}
