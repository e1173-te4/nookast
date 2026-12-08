package ru.e1173.nookast.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The volume boost of the second version of the sound (DEC-071; the only effect left since DEC-075):
 * its dense mode above +12 dB, measured on synthetic speech. Numbers are printed for the report.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class SoundV2Test {
    private val rate = 48_000

    @Test
    fun `the new maximum is denser than 1_2_5's without passing the ceiling`() {
        val signal = speech()
        scaleToLufs(signal, -16.0)
        val ceiling = (32_768 * 10.0.pow(-1.0 / 20)).toInt()
        for (i in signal.indices) signal[i] = signal[i].toInt().coerceIn(-ceiling, ceiling).toShort()
        val from = 7 * rate
        val count = 5 * rate
        val old = processor().apply { densityEnabled = false; parameters = SoundParameters(volumeDb = 24) }
        val oldOut = run(old, signal)
        val new = processor().apply { parameters = SoundParameters(volumeDb = 30) }
        val newOut = run(new, signal)
        val oldLufs = lufs(oldOut, from, count)
        val newLufs = lufs(newOut, from, count)
        val peak = newOut.maxOf { abs(it.toInt()) }
        println("volume max: 1.2.5 (+24) ${"%.2f".format(oldLufs)} LUFS, new (+30) ${"%.2f".format(newLufs)} LUFS, peak ${"%.2f".format(20 * log10(peak / 32_768.0))} dBFS")
        assertTrue("new $newLufs", newLufs >= -8.0)
        assertTrue("gain ${newLufs - oldLufs}", newLufs - oldLufs >= 2.5)
        assertTrue("peak $peak", peak <= ceiling + 1)
        assertEquals(0L, new.clampedSamples)
    }

    @Test
    fun `up to +12 dB nothing new happens, a gain stays a gain`() {
        val signal = speech()
        for (db in listOf(1, 6, 12)) {
            val with = run(processor().apply { parameters = SoundParameters(volumeDb = db) }, signal)
            val without = run(processor().apply { densityEnabled = false; parameters = SoundParameters(volumeDb = db) }, signal)
            assertArrayEquals("+$db dB", without, with)
        }
        val sine = ShortArray(4 * rate) { (sin(2 * PI * 1_000.0 * it / rate) * 3_000).toInt().toShort() }
        val out = run(processor().apply { parameters = SoundParameters(volumeDb = 1) }, sine)
        val gain = 20 * log10(tone(out, rate, 2 * rate, 1_000.0) / tone(sine, rate, 2 * rate, 1_000.0))
        assertEquals(1.0, gain, .1)
    }

    @Test
    fun `a 1 kHz sine at +12 dB stays under 0_5 percent distortion`() {
        val sine = ShortArray(4 * rate) { (sin(2 * PI * 1_000.0 * it / rate) * 32_767 * 10.0.pow(-30.0 / 20)).toInt().toShort() }
        val out = run(processor().apply { parameters = SoundParameters(volumeDb = 12) }, sine)
        val fundamental = tone(out, rate, 2 * rate, 1_000.0)
        var harmonics = 0.0
        for (k in 2..7) harmonics += tone(out, rate, 2 * rate, 1_000.0 * k).pow(2)
        val thd = sqrt(harmonics) / fundamental * 100
        println("THD at +12 dB: ${"%.4f".format(thd)} %")
        assertTrue("thd $thd", thd < .5)
    }

    @Test
    fun `the soft clip does not fold its harmonics back into the band`() {
        val sine = ShortArray(4 * rate) { (sin(2 * PI * 7_000.0 * it / rate) * 32_767 * 10.0.pow(-6.0 / 20)).toInt().toShort() }
        val out = run(processor().apply { parameters = SoundParameters(volumeDb = 30) }, sine)
        val worst = listOf(1_000.0, 6_000.0, 13_000.0, 20_000.0).maxOf { 20 * log10(tone(out, rate, 2 * rate, it) / 32_768.0 + 1e-12) }
        println("aliasing at +30 dB, 7 kHz: worst ${"%.1f".format(worst)} dBFS")
        assertTrue("alias $worst", worst < -60.0)
    }

    // Helpers.

    private fun processor() = SoundProcessor().apply {
        configure(AudioProcessor.AudioFormat(rate, 1, C.ENCODING_PCM_16BIT))
        flush()
    }

    private fun run(processor: SoundProcessor, input: ShortArray): ShortArray {
        val output = ShortArray(input.size + 8_192)
        var written = 0
        var position = 0
        while (position < input.size) {
            val end = minOf(input.size, position + 4_096)
            val buffer = ByteBuffer.allocateDirect((end - position) * 2).order(ByteOrder.nativeOrder())
            buffer.asShortBuffer().put(input, position, end - position)
            processor.queueInput(buffer)
            val out = processor.output.order(ByteOrder.nativeOrder())
            while (out.remaining() >= 2) output[written++] = out.short
            position = end
        }
        processor.queueEndOfStream()
        val out = processor.output.order(ByteOrder.nativeOrder())
        while (out.remaining() >= 2) output[written++] = out.short
        return output.copyOf(written)
    }

    /** Noise shaped like speech (a 4 Hz syllable envelope with gaps), the long-term speech spectrum. */
    private fun speech(seconds: Double = 12.0, seed: Int = 7): ShortArray {
        val random = java.util.Random(seed.toLong())
        // The long-term speech spectrum: a peak near 500 Hz, 6 dB an octave down on either side.
        var lp500 = 0.0
        var lp150 = 0.0
        val out = ShortArray((rate * seconds).toInt()) { i ->
            val t = i.toDouble() / rate
            val envelope = (0.5 + 0.5 * sin(2 * PI * 4 * t)).pow(2) * if ((t % 2.3) < 2.0) 1.0 else 0.15
            val white = random.nextDouble() * 2 - 1
            lp500 += .0634 * (white - lp500)
            lp150 += .0194 * (lp500 - lp150)
            val band = (lp500 - lp150) * 3
            (band * envelope * 20_000).toInt().coerceIn(-32_768, 32_767).toShort()
        }
        scaleToLufs(out, -20.0)
        return out
    }

    private fun tone(x: ShortArray, from: Int, count: Int, frequency: Double): Double {
        var re = 0.0
        var im = 0.0
        for (n in 0 until count) {
            val w = 2 * PI * frequency * n / rate
            val v = x[from + n].toDouble()
            re += v * cos(w)
            im -= v * sin(w)
        }
        return hypot(re, im) * 2 / count
    }

    /** BS.1770 loudness of a mono signal, with the tests' own K-weighted meter. */
    private fun lufs(x: ShortArray, from: Int, count: Int): Double {
        val meter = LoudnessMeter(rate, 1)
        var energy = 0.0
        var blocks = 0
        for (n in 0 until from + count) {
            if (meter.add(0, x[n] / 32_768.0) && n >= from) {
                val l = meter.loudness(1)
                if (l > -70) {
                    energy += 10.0.pow((l + 0.691) / 10)
                    blocks++
                }
            }
        }
        return LoudnessMeter.lufs(energy / blocks)
    }

    private fun scaleToLufs(x: ShortArray, target: Double) {
        val factor = 10.0.pow((target - lufs(x, 0, x.size)) / 20)
        for (i in x.indices) x[i] = (x[i] * factor).toInt().coerceIn(-32_768, 32_767).toShort()
    }
}
