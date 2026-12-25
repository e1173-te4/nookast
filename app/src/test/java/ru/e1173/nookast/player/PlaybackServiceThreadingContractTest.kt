package ru.e1173.nookast.player

import androidx.media3.common.Player
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackServiceThreadingContractTest {
    @Test
    fun `player polling stays on main and persistence stays on IO`() {
        val source = locatePlaybackService().readText()

        assertTrue(source.contains("Dispatchers.Main.immediate"))
        assertTrue(source.contains("periodicProgressJob = playerScope.launch"))
        assertTrue(source.contains("PlaybackProgressWriter("))
        assertTrue(source.contains("override fun onTaskRemoved"))
        assertTrue(source.contains("persistFinalProgressSynchronously()"))
        assertTrue(source.contains("CoroutineScope(SupervisorJob() + Dispatchers.IO"))
        assertFalse(source.contains("periodicProgressJob = ioScope.launch"))
    }

    @Test
    fun `restoring the same place after a lost stream is not a user seek`() {
        // BL-103: inside the part gone back over (SYNC.md 5.10a) it would take every device back.
        val retry = locatePlaybackService().readText().substringAfter("private fun retryCurrentSource(").substringBefore("\n    }")

        assertTrue(retry.indexOf("appSeekPending = true") in 0 until retry.indexOf("player.seekTo("))
    }

    @Test
    fun `another source for the same episode is not a new start`() {
        // Listened to 1200 without a network, the server still at 600: a new control read would go back there (S115).
        val moved = "https://server/copy.mp3"
        assertTrue(isOwnSourceSwitch(moved, "7", "7", moved, PLAYLIST_CHANGED))
        assertFalse("nothing was switched", isOwnSourceSwitch(null, "7", "7", moved, PLAYLIST_CHANGED))
        assertFalse("another address", isOwnSourceSwitch(moved, "7", "7", "https://host/7.mp3", PLAYLIST_CHANGED))
        assertFalse("another episode", isOwnSourceSwitch(moved, "7", "8", moved, PLAYLIST_CHANGED))
        assertFalse("the queue went on", isOwnSourceSwitch(moved, "7", "7", moved, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO))

        // Media3 reports the transition later when the switch comes from its own callback (onPlayerError).
        val source = locatePlaybackService().readText()
        assertEquals(2, Regex("switchingToUrl = \\w+\\.toString\\(\\)\\s+player\\.replaceMediaItem\\(").findAll(source).count())
        val kept = source.substringAfter("if (!sourceSwitched) {").substringBefore("\n        }")
        listOf("controlReadJob?.cancel()", "controlReadMediaId = null", "heardMediaId = null", "rewoundFromMs = ").forEach {
            assertTrue(it, kept.contains(it))
        }
    }

    @Test
    fun `an episode finished here no longer waits for the server's place`() {
        // S116: a late answer, before or after a new Play, would seek and take "played" off on every device.
        val complete = locatePlaybackService().readText().substringAfter("complete = {").substringBefore("startOverMs = ")
        val cancelled = complete.indexOf("controlReadJob?.cancel()")

        assertTrue(cancelled in 0 until complete.indexOf("ProgressCause.COMPLETE"))
        assertTrue(complete.contains("::startDecided"))
    }

    private fun locatePlaybackService(): File {
        val relative = "src/main/java/ru/e1173/nookast/player/PlaybackService.kt"
        val workingDirectory = requireNotNull(System.getProperty("user.dir"))
        return generateSequence(File(workingDirectory)) { it.parentFile }
            .flatMap { root -> sequenceOf(File(root, relative), File(root, "app/$relative")) }
            .firstOrNull(File::isFile)
            ?: error("PlaybackService.kt was not found from the test working directory")
    }

    private companion object {
        const val PLAYLIST_CHANGED = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
    }
}
