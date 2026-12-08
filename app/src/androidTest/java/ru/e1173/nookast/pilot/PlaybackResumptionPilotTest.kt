package ru.e1173.nookast.pilot

import android.content.ComponentName
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import org.junit.runner.RunWith
import ru.e1173.nookast.NookastApplication
import ru.e1173.nookast.data.local.CurrentPlaybackContextEntity
import ru.e1173.nookast.data.local.pinePodsEpisodeCacheKey
import ru.e1173.nookast.player.PlaybackService

/**
 * R-03 pilot, first half: playback resumption through the system media session after the process
 * is gone. This instrumented half runs inside the app process, so it cannot outlive a process
 * stop; tools/run-resume-pilot.ps1 runs it, then stops the process, sends Play through
 * `cmd media_session` and checks the session the system sees.
 *
 * The data needs no account: the app is signed out, the episode is a generated WAV in the app's
 * files directory, and its playback context is written to Room the way the service writes it.
 * The test plays the episode through the app's own session, seeks, pauses, and waits until the
 * service has saved the paused position. Each step fails with its own number and name.
 * The expected episode and position go to the runner as instrumentation status (`r03.*`).
 */
@RunWith(AndroidJUnit4::class)
class PlaybackResumptionPilotTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as NookastApplication

    @Test
    fun seedPlaySeekAndPause() = runBlocking {
        val audio = step(1, "seed episode") {
            val file = File(app.filesDir, AUDIO_FILE_NAME)
            writeToneWav(file, DURATION_MS)
            app.graph.database.offlineCacheDao().upsertCurrentPlaybackContext(seededContext(file))
            file
        }
        val controller = step(2, "connect to the app's media session") {
            val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
            withContext(Dispatchers.Main) {
                MediaController.Builder(app, token)
                    .setApplicationLooper(Looper.getMainLooper())
                    .buildAsync()
            }.get(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        }
        try {
            step(3, "play the seeded episode") {
                onMain { controller.play() }
                awaitOrFail("not playing within ${PLAY_TIMEOUT_MS / 1_000} s") {
                    onMain { controller.isPlaying }
                }
                val title = onMain { controller.mediaMetadata.title?.toString() }
                check(title == EPISODE_TITLE) { "playing \"$title\" instead of \"$EPISODE_TITLE\"" }
            }
            val pausedAt = step(4, "seek to ${SEEK_TO_MS / 1_000} s and pause") {
                onMain { controller.seekTo(SEEK_TO_MS) }
                awaitOrFail("position did not pass ${(SEEK_TO_MS + PLAY_AFTER_SEEK_MS) / 1_000} s") {
                    onMain { controller.isPlaying && controller.currentPosition >= SEEK_TO_MS + PLAY_AFTER_SEEK_MS }
                }
                onMain { controller.pause() }
                awaitOrFail("player did not pause") {
                    onMain { !controller.isPlaying && controller.playbackState != Player.STATE_BUFFERING }
                }
                onMain { controller.currentPosition }
            }
            step(5, "paused position saved") {
                val dao = app.graph.database.offlineCacheDao()
                var saved: CurrentPlaybackContextEntity? = null
                awaitOrFail("saved position never came within $SAVE_TOLERANCE_MS ms of $pausedAt ms") {
                    saved = dao.getCurrentPlaybackContext()
                    saved?.let { it.pinePodsEpisodeId == EPISODE_ID && abs(it.positionMs - pausedAt) <= SAVE_TOLERANCE_MS } == true
                }
                report(
                    "r03.episode_id" to EPISODE_ID.toString(),
                    "r03.episode_title" to EPISODE_TITLE,
                    "r03.paused_ms" to pausedAt.toString(),
                    "r03.saved_ms" to saved?.positionMs.toString(),
                    "r03.media_url" to audio.toURI().toString(),
                )
            }
        } finally {
            onMain { controller.release() }
        }
    }

    private fun seededContext(file: File) = CurrentPlaybackContextEntity(
        episodeCacheKey = pinePodsEpisodeCacheKey(EPISODE_ID),
        pinePodsEpisodeId = EPISODE_ID,
        podcastId = null,
        episodeTitle = EPISODE_TITLE,
        podcastName = PODCAST_NAME,
        artworkUrl = "",
        mediaUrl = file.toURI().toString(),
        description = "",
        publishedAt = "",
        positionMs = 0,
        durationMs = DURATION_MS,
        completed = false,
        updatedAtEpochMs = System.currentTimeMillis(),
    )

    private fun report(vararg values: Pair<String, String>) {
        val bundle = Bundle()
        values.forEach { (key, value) -> bundle.putString(key, value) }
        instrumentation.sendStatus(STATUS_CODE, bundle)
    }

    private suspend fun <T> step(number: Int, name: String, block: suspend () -> T): T = try {
        block()
    } catch (error: Throwable) {
        throw AssertionError("R-03 step $number/$STEPS ($name) failed: ${error.message ?: error.javaClass.simpleName}", error)
    }

    private suspend fun awaitOrFail(failure: String, condition: suspend () -> Boolean) {
        val met = withTimeoutOrNull(PLAY_TIMEOUT_MS) {
            while (!condition()) delay(POLL_MS)
            true
        }
        check(met == true) { failure }
    }

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    /** A quiet tone near 440 Hz, mono 16-bit PCM at 8 kHz: about 1 MB a minute, decoded everywhere. */
    private fun writeToneWav(file: File, durationMs: Long) {
        val samples = (SAMPLE_RATE * durationMs / 1_000).toInt()
        val dataBytes = samples * 2
        val period = ShortArray(SAMPLE_RATE / TONE_HZ) { i ->
            (sin(2 * PI * i * TONE_HZ / SAMPLE_RATE) * TONE_AMPLITUDE).toInt().toShort()
        }
        RandomAccessFile(file, "rw").use { out ->
            out.setLength(0)
            val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + dataBytes); put("WAVE".toByteArray())
                put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
                putInt(SAMPLE_RATE); putInt(SAMPLE_RATE * 2); putShort(2); putShort(16)
                put("data".toByteArray()); putInt(dataBytes)
            }
            out.write(header.array())
            val chunk = java.nio.ByteBuffer.allocate(SAMPLE_RATE * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            var written = 0
            while (written < samples) {
                chunk.clear()
                val count = minOf(SAMPLE_RATE, samples - written)
                repeat(count) { chunk.putShort(period[(written + it) % period.size]) }
                out.write(chunk.array(), 0, count * 2)
                written += count
            }
        }
    }

    private companion object {
        const val STEPS = 5

        /** Not one of the runner's own codes (0 passed, 1 started, -1 to -4 failures). */
        const val STATUS_CODE = 1_000
        const val EPISODE_ID = 990_301
        const val EPISODE_TITLE = "Nookast resume pilot episode"
        const val PODCAST_NAME = "Nookast test podcast"
        const val AUDIO_FILE_NAME = "r03-resume-pilot.wav"
        const val DURATION_MS = 10L * 60 * 1_000
        const val SEEK_TO_MS = 125_000L
        const val PLAY_AFTER_SEEK_MS = 2_000L
        const val SAVE_TOLERANCE_MS = 1_500L
        const val CONNECT_TIMEOUT_S = 20L
        const val PLAY_TIMEOUT_MS = 20_000L
        const val POLL_MS = 200L
        const val SAMPLE_RATE = 8_000
        const val TONE_HZ = 440
        const val TONE_AMPLITUDE = 3_000.0
    }
}
