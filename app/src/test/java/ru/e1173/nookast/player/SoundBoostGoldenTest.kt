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
            "44100/1/false/18=3be182b3\n" +
            "44100/1/false/24=c8bc78cf\n" +
            "44100/1/false/30=e9ab660a\n" +
            "44100/1/true/6=6e15a0a9\n" +
            "44100/1/true/12=df90fff5\n" +
            "44100/1/true/18=2730a105\n" +
            "44100/1/true/24=5dd1d0c\n" +
            "44100/1/true/30=a7f5cd9a\n" +
            "44100/2/false/6=a8d9881d\n" +
            "44100/2/false/12=73189dbc\n" +
            "44100/2/false/18=5a22dcb0\n" +
            "44100/2/false/24=20ae544e\n" +
            "44100/2/false/30=61065635\n" +
            "44100/2/true/6=78d07200\n" +
            "44100/2/true/12=72a438fa\n" +
            "44100/2/true/18=64e28cb8\n" +
            "44100/2/true/24=33b6fe79\n" +
            "44100/2/true/30=2688977a\n" +
            "48000/1/false/6=6074d6d9\n" +
            "48000/1/false/12=a54fbfd5\n" +
            "48000/1/false/18=154b4b7\n" +
            "48000/1/false/24=a2cc903\n" +
            "48000/1/false/30=78d6ccd1\n" +
            "48000/1/true/6=eef94cde\n" +
            "48000/1/true/12=1589e878\n" +
            "48000/1/true/18=d79be06a\n" +
            "48000/1/true/24=15b76a97\n" +
            "48000/1/true/30=31976fc1\n" +
            "48000/2/false/6=a0c19b9d\n" +
            "48000/2/false/12=af405248\n" +
            "48000/2/false/18=52744760\n" +
            "48000/2/false/24=9b223d23\n" +
            "48000/2/false/30=656eb3f4\n" +
            "48000/2/true/6=b9513e79\n" +
            "48000/2/true/12=7eb4ddb5\n" +
            "48000/2/true/18=f8fb5cc7\n" +
            "48000/2/true/24=3f5c4751\n" +
            "48000/2/true/30=4ace7d37\n"
    }
}
