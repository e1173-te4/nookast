package ru.e1173.nookast.player

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackContinuityContractTest {
    @Test
    fun `room queue synchronization edits the playlist without reprepare`() {
        // Q-31: the service follower is the one actor that edits the playlist (SYNC §6.8).
        val synchronizeQueue = locateMainSource("player/QueuePlaylistSync.kt").readText()

        assertTrue(synchronizeQueue.contains("planPlaylistEdits"))
        assertTrue(synchronizeQueue.contains("moveMediaItem"))
        assertFalse(synchronizeQueue.contains("setMediaItems"))
        assertFalse(synchronizeQueue.contains("prepare()"))
        assertFalse(synchronizeQueue.contains("pause()"))
    }

    @Test
    fun `the service follows the queue and the screen does not edit the playlist`() {
        // Q-31: two actors editing one playlist through a controller could insert an item twice.
        assertTrue(locateMainSource("player/PlaybackService.kt").readText().contains("QueuePlaylistFollower("))
        assertFalse(locateMainSource("ui/NookastRoot.kt").readText().contains("synchronizeQueue"))
        assertFalse(locateMainSource("player/PlaybackViewModel.kt").readText().contains("QueuePlaylistSync"))
    }

    @Test
    fun `service delegates focus calls and noisy output handling to exoplayer`() {
        val source = locateMainSource("player/PlaybackService.kt").readText()

        assertTrue(source.contains("setAudioAttributes(audioAttributes, true)"))
        assertTrue(source.contains("setHandleAudioBecomingNoisy(true)"))
        assertTrue(source.contains("registerDefaultNetworkCallback"))
    }

    private fun locateMainSource(relative: String): File {
        val workingDirectory = requireNotNull(System.getProperty("user.dir"))
        return generateSequence(File(workingDirectory)) { it.parentFile }
            .map { root -> File(root, "src/main/java/ru/e1173/nookast/$relative") }
            .plus(
                generateSequence(File(workingDirectory)) { it.parentFile }
                    .map { root -> File(root, "app/src/main/java/ru/e1173/nookast/$relative") },
            )
            .firstOrNull(File::isFile)
            ?: error("$relative was not found from the test working directory")
    }
}
