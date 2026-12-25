package ru.e1173.nookast.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackRecoveryPolicyTest {
    @Test
    fun `failed rss source selects pinepods and never repeats an attempted url`() {
        val rss = "https://cdn.example/episode.mp3"
        val pinePods = "https://pinepods.example/api/episodes/7/download"
        assertEquals(
            pinePods,
            nextRecoverySource(rss, rss, pinePods, setOf(rss)),
        )
        assertNull(nextRecoverySource(pinePods, rss, pinePods, setOf(rss, pinePods)))
    }

    @Test
    fun `new retry cycle uses bounded exponential delay`() {
        assertEquals(2_000L, recoveryRetryDelayMs(0))
        assertEquals(16_000L, recoveryRetryDelayMs(3))
        assertEquals(60_000L, recoveryRetryDelayMs(20))
    }

    // Wi-Fi without internet (CYCLE-1.2.8 §1.3, DEC-081): after 30 s the player says «no connection»
    // honestly, the service keeps trying in the background and the sound returns by itself.

    @Test
    fun `wait without validated network turns into no connection after 30 s`() {
        assertFalse(noConnectionShown(waitingSinceMs = 1_000, nowMs = 30_999, networkValidated = false))
        assertTrue(noConnectionShown(waitingSinceMs = 1_000, nowMs = 31_000, networkValidated = false))
    }

    @Test
    fun `a slow start on a working network is not called no connection`() {
        assertFalse(noConnectionShown(waitingSinceMs = 1_000, nowMs = 120_000, networkValidated = true))
    }

    @Test
    fun `nothing waits, nothing is shown`() {
        assertFalse(noConnectionShown(waitingSinceMs = 0, nowMs = 120_000, networkValidated = false))
    }

    @Test
    fun `retries never give up while the network has no internet, up to half an hour`() {
        // On a network without internet the retries go on in the background (DEC-081)...
        assertFalse(recoveryGivesUp(attempt = 8, networkValidated = false, waitingMs = 29 * 60_000L))
        assertFalse(recoveryGivesUp(attempt = 40, networkValidated = false, waitingMs = 29 * 60_000L))
        // ...but not forever: a car left in a garage stops draining the battery (P-10).
        assertTrue(recoveryGivesUp(attempt = 40, networkValidated = false, waitingMs = 30 * 60_000L))
    }

    @Test
    fun `on a working network a source that keeps failing stops after the usual attempts`() {
        assertFalse(recoveryGivesUp(attempt = 7, networkValidated = true, waitingMs = 60_000L))
        assertTrue(recoveryGivesUp(attempt = 8, networkValidated = true, waitingMs = 60_000L))
    }

    @Test
    fun `the internet coming back on the same network retries at once`() {
        assertTrue(retriesOnValidation(wasValidated = false, nowValidated = true))
        assertFalse(retriesOnValidation(wasValidated = true, nowValidated = true))
        assertFalse(retriesOnValidation(wasValidated = true, nowValidated = false))
        // The first report after registration only tells what the network is.
        assertFalse(retriesOnValidation(wasValidated = null, nowValidated = true))
    }

    @Test
    fun `without internet a remote source is retried whatever its error says`() {
        // A captive portal page parses as garbage, a router refuses: neither says anything of the episode.
        assertEquals(PlaybackErrorKind.TRANSIENT, offlineAwareErrorKind(PlaybackErrorKind.UNSUPPORTED, remote = true, networkValidated = false))
        assertEquals(PlaybackErrorKind.TRANSIENT, offlineAwareErrorKind(PlaybackErrorKind.MISSING, remote = true, networkValidated = false))
        // On a working network, and for a local file, the error keeps its meaning.
        assertEquals(PlaybackErrorKind.MISSING, offlineAwareErrorKind(PlaybackErrorKind.MISSING, remote = true, networkValidated = true))
        assertEquals(PlaybackErrorKind.MISSING, offlineAwareErrorKind(PlaybackErrorKind.MISSING, remote = false, networkValidated = false))
    }

    @Test
    fun `the main button keeps Pause while a failed stream waits for its next retry`() {
        val idle = androidx.media3.common.Player.STATE_IDLE
        val buffering = androidx.media3.common.Player.STATE_BUFFERING
        assertTrue(playbackIntended(isPlaying = false, playWhenReady = true, state = idle, remote = true, failed = true))
        assertTrue(playbackIntended(isPlaying = false, playWhenReady = true, state = buffering, remote = true, failed = true))
        // Stopped by the listener or by the service giving up: Play.
        assertFalse(playbackIntended(isPlaying = false, playWhenReady = false, state = idle, remote = true, failed = true))
        // A STOP from a headset leaves IDLE without an error: nobody retries.
        assertFalse(playbackIntended(isPlaying = false, playWhenReady = true, state = idle, remote = true, failed = false))
        // Nobody retries a local file, so a failed one offers Play.
        assertFalse(playbackIntended(isPlaying = false, playWhenReady = true, state = idle, remote = false, failed = true))
        assertFalse(playbackIntended(isPlaying = false, playWhenReady = true, state = androidx.media3.common.Player.STATE_ENDED, remote = true, failed = true))
    }

    @Test
    fun `an error shows once the player has stopped trying, and says what is wrong`() {
        val network = androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        val missing = androidx.media3.common.PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
        // While the service retries, the line under the button speaks, not the error.
        assertNull(stoppedError(network, playWhenReady = true, remote = true, networkValidated = { false }))
        assertEquals(PlaybackError.NO_CONNECTION, stoppedError(network, playWhenReady = false, remote = true, networkValidated = { false }))
        assertEquals(PlaybackError.PLAYBACK, stoppedError(network, playWhenReady = false, remote = true, networkValidated = { true }))
        // The server answered with an error status: no promise that Play helps.
        val status = androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        assertEquals(PlaybackError.SOURCE_REFUSED, stoppedError(status, playWhenReady = false, remote = true, networkValidated = { true }))
        // The service saw a 404: the file is gone, whatever the sign-in.
        assertEquals(PlaybackError.SOURCE_MISSING, stoppedError(status, playWhenReady = false, remote = true, kind = PlaybackErrorKind.MISSING, networkValidated = { true }))
        assertEquals(PlaybackError.SOURCE_REFUSED, stoppedError(status, playWhenReady = false, remote = true, kind = PlaybackErrorKind.TRANSIENT, networkValidated = { true }))
        assertEquals(PlaybackError.NO_CONNECTION, stoppedError(status, playWhenReady = false, remote = true, kind = PlaybackErrorKind.MISSING, networkValidated = { false }))
        // A local file is not retried: its error shows at once and has nothing to do with the network.
        assertEquals(PlaybackError.SOURCE_MISSING, stoppedError(missing, playWhenReady = true, remote = false, networkValidated = { false }))
        assertNull(stoppedError(null, playWhenReady = false, remote = true, networkValidated = { false }))
    }
}
