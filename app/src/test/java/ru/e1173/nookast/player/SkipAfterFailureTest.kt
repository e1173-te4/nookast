package ru.e1173.nookast.player

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A skip to another episode while the failed one waits for its retry (review of 16.12.2026). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SkipAfterFailureTest {
    private fun failedPlayer(): ExoPlayer {
        val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        player.setMediaItems(listOf("1", "2").map { MediaItem.Builder().setMediaId(it).setUri("file:///missing-$it.mp3").build() })
        player.playWhenReady = true
        player.prepare()
        val deadline = System.currentTimeMillis() + 20_000
        while (player.playerError == null && System.currentTimeMillis() < deadline) {
            // Moves the clock too: the playback thread posts its work with a delay.
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            Thread.sleep(10)
        }
        assertNotNull(player.playerError)
        return player
    }

    @Test
    fun `a skip alone leaves the new episode unloaded, the service loads it`() {
        val player = failedPlayer()
        try {
            player.seekToNextMediaItem()
            assertEquals("2", player.currentMediaItem?.mediaId)
            assertEquals(Player.STATE_IDLE, player.playbackState)
            assertNotNull("the old error stays", player.playerError)
            player.loadAfterFailedItem()
            assertNull(player.playerError)
            assertTrue(player.playbackState != Player.STATE_IDLE)
        } finally {
            player.release()
        }
    }

    @Test
    fun `a skip on pause loads nothing`() {
        val player = failedPlayer()
        try {
            player.pause()
            player.seekToNextMediaItem()
            player.loadAfterFailedItem()
            assertEquals(Player.STATE_IDLE, player.playbackState)
        } finally {
            player.release()
        }
    }
}
