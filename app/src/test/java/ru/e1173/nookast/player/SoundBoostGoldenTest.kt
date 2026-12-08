package ru.e1173.nookast.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The volume boost sounds exactly as it did before the panel kept only the boost (DEC-075): the
 * output bytes of every boost step, on both routes, both channel counts and two rates, hashed on
 * the code before the cut.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class SoundBoostGoldenTest {

    @Test
    fun `the boost output is unchanged bit for bit`() {
        val actual = StringBuilder()
        for (rate in listOf(44_100, 48_000)) {
            for (channels in listOf(1, 2)) {
                for (speaker in listOf(false, true)) {
                    for (db in listOf(6, 12, 18, 24, 30)) {
                        val processor = SoundProcessor().apply {
                            configure(AudioProcessor.AudioFormat(rate, channels, C.ENCODING_PCM_16BIT))
                            flush()
                            parameters = SoundParameters(volumeDb = db, speakerRoute = speaker)
                        }
                        val output = run(processor, signal(rate, channels, seed = rate + channels), channels)
                        val crc = CRC32().apply { update(output) }.value
                        actual.append("$rate/$channels/$speaker/$db=${java.lang.Long.toHexString(crc)}\n")
                    }
                }
            }
        }
        assertEquals(EXPECTED, actual.toString())
    }

    /** Speech-like noise with a syllable envelope over a quiet 120 Hz hum, 1.5 s. */
    private fun signal(rate: Int, channels: Int, seed: Int): ShortArray {
        val random = java.util.Random(seed.toLong())
        var low = 0.0
        val frames = rate * 3 / 2
        val samples = ShortArray(frames * channels)
        for (i in 0 until frames) {
            val t = i.toDouble() / rate
            val envelope = (0.5 + 0.5 * sin(2 * PI * 4 * t)).pow(2)
            low += 0.2 * ((random.nextDouble() * 2 - 1) - low)
            val hum = 0.02 * sin(2 * PI * 120 * t)
            for (c in 0 until channels) {
                val side = if (c == 0) 1.0 else 0.7
                samples[i * channels + c] = ((low * envelope * side * 0.5 + hum) * 32_767).toInt().toShort()
            }
        }
        return samples
    }

    private fun run(processor: SoundProcessor, input: ShortArray, channels: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var position = 0
        while (position < input.size) {
            val end = minOf(input.size, position + 1_000 * channels)
            val chunk = input.copyOfRange(position, end)
            processor.queueInput(
                ByteBuffer.allocateDirect(chunk.size * 2).order(ByteOrder.nativeOrder()).apply { asShortBuffer().put(chunk) },
            )
            drain(processor, out)
            position = end
        }
        processor.queueEndOfStream()
        drain(processor, out)
        return out.toByteArray()
    }

    private fun drain(processor: SoundProcessor, into: java.io.ByteArrayOutputStream) {
        val buffer = processor.output
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        into.write(bytes)
    }

    private companion object {
        const val EXPECTED =
            "44100/1/false/6=254609d2\n" +
            "44100/1/false/12=760561f3\n" +
            "44100/1/false/18=343f4733\n" +
            "44100/1/false/24=3967c987\n" +
            "44100/1/false/30=7ee61857\n" +
            "44100/1/true/6=6e15a0a9\n" +
            "44100/1/true/12=df90fff5\n" +
            "44100/1/true/18=5c16639a\n" +
            "44100/1/true/24=186ef23f\n" +
            "44100/1/true/30=8a9c0a3c\n" +
            "44100/2/false/6=a8d9881d\n" +
            "44100/2/false/12=73189dbc\n" +
            "44100/2/false/18=eb8bbcc\n" +
            "44100/2/false/24=2248ffba\n" +
            "44100/2/false/30=c22a8d19\n" +
            "44100/2/true/6=78d07200\n" +
            "44100/2/true/12=72a438fa\n" +
            "44100/2/true/18=37cbde4c\n" +
            "44100/2/true/24=bcaefd83\n" +
            "44100/2/true/30=525bb738\n" +
            "48000/1/false/6=6074d6d9\n" +
            "48000/1/false/12=a54fbfd5\n" +
            "48000/1/false/18=502c8c00\n" +
            "48000/1/false/24=7397152c\n" +
            "48000/1/false/30=47a9eab6\n" +
            "48000/1/true/6=eef94cde\n" +
            "48000/1/true/12=1589e878\n" +
            "48000/1/true/18=fb12a703\n" +
            "48000/1/true/24=a18a9071\n" +
            "48000/1/true/30=b089ba0d\n" +
            "48000/2/false/6=a0c19b9d\n" +
            "48000/2/false/12=af405248\n" +
            "48000/2/false/18=80f79607\n" +
            "48000/2/false/24=3855034e\n" +
            "48000/2/false/30=b98cba40\n" +
            "48000/2/true/6=b9513e79\n" +
            "48000/2/true/12=7eb4ddb5\n" +
            "48000/2/true/18=40ddbfc0\n" +
            "48000/2/true/24=52b78f5c\n" +
            "48000/2/true/30=7f83731d\n"
    }
}
