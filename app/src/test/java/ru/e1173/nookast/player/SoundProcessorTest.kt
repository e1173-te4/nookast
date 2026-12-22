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
 * The sound processor (audio rework З, DEC-060; the volume boost only since DEC-075). The player is P0:
 * these are the scenario tests of З14, written against the specification with their own reference
 * maths (the published BS.1770 coefficients, Goertzel), not against the processor's code.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class SoundProcessorTest {

    // a) and j)

    @Test
    fun `everything off the output is the input bit for bit, every frame comes out`() {
        for (rate in listOf(22_050, 44_100, 48_000)) {
            for (channels in listOf(1, 2)) {
                val input = noise(rate, channels, seconds = 0.7, amplitude = 0.9, seed = rate + channels)
                for (splits in listOf(intArrayOf(4_096), intArrayOf(1, 37, 999, 3, 512), intArrayOf(7))) {
                    val processor = configured(rate, channels)
                    val output = run(processor, input, channels, splits)
                    assertArrayEquals("rate=$rate channels=$channels splits=${splits.toList()}", input, output)
                }
            }
        }
    }

    @Test
    fun `a stream shorter than the lookahead still comes out whole`() {
        val input = noise(48_000, 2, seconds = 0.001, amplitude = 0.5, seed = 3)
        val processor = configured(48_000, 2)
        processor.parameters = SoundParameters(volumeDb = 6)
        assertEquals(input.size, run(processor, input, 2, intArrayOf(4_096)).size)
        val off = configured(48_000, 2)
        assertArrayEquals(input, run(off, input, 2, intArrayOf(4_096)))
    }

    @Test
    fun `with everything on frames out equal frames in`() {
        val input = noise(44_100, 2, seconds = 1.3, amplitude = 0.5, seed = 5)
        val processor = configured(44_100, 2)
        processor.parameters = everythingOn()
        assertEquals(input.size, run(processor, input, 2, intArrayOf(1, 333, 4_096)).size)
    }

    @Test
    fun `other formats pass through and are reported unsupported`() {
        for (encoding in listOf(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_8BIT)) {
            val processor = SoundProcessor()
            processor.configure(AudioProcessor.AudioFormat(48_000, 2, encoding))
            processor.flush()
            assertTrue(!processor.isActive)
            assertTrue(!processor.supported)
        }
        val six = SoundProcessor()
        six.configure(AudioProcessor.AudioFormat(48_000, 6, C.ENCODING_PCM_16BIT))
        assertTrue(!six.supported)
    }

    // b)

    @Test
    fun `changing any parameter during playback neither reconfigures nor flushes`() {
        val processor = configured(48_000, 2)
        val configures = processor.configures
        val flushes = processor.flushes
        val chunk = sine(48_000, 2, 440.0, -20.0, seconds = 0.05)
        val variants = listOf(
            SoundParameters(),
            SoundParameters(volumeDb = 12),
            SoundParameters(volumeDb = 12, speakerRoute = true),
            everythingOn(),
            SoundParameters(volumeDb = 6),
            SoundParameters(),
        )
        var framesIn = 0
        var framesOut = 0
        repeat(40) { i ->
            processor.parameters = variants[i % variants.size]
            processor.queueInput(pcm(chunk))
            framesIn += chunk.size / 2
            framesOut += processor.output.remaining() / 4
        }
        assertEquals(configures, processor.configures)
        assertEquals(flushes, processor.flushes)
        assertTrue(processor.isActive)
        // The limiter's 5 ms lookahead and the soft clipper's filters (DEC-071).
        val delay = 240 + SoftClipper.LATENCY
        assertEquals(framesIn - delay, framesOut)
    }

    @Test
    fun `switching on and off mid-tone never leaves a gap`() {
        val rate = 48_000
        val input = sine(rate, 2, 300.0, -12.0, seconds = 2.0)
        val processor = configured(rate, 2)
        val output = ShortArray(input.size)
        var written = 0
        var position = 0
        var step = 0
        while (position < input.size) {
            processor.parameters = if (step % 2 == 0) everythingOn() else SoundParameters()
            if (step == 7) processor.parameters = SoundParameters(volumeDb = 12)
            val end = minOf(input.size, position + 2 * 2_400)
            processor.queueInput(pcm(input.copyOfRange(position, end)))
            written = drain(processor, output, written)
            position = end
            step++
        }
        processor.queueEndOfStream()
        drain(processor, output, written)
        // A 300 Hz tone crosses zero every 1.7 ms: no run of near-silence longer than 3 ms inside.
        var run = 0
        var longest = 0
        for (i in 2 * 480 until output.size - 2 * 480 step 2) {
            run = if (abs(output[i].toInt()) < 40) run + 1 else 0
            longest = maxOf(longest, run)
        }
        assertTrue("longest near-silent run $longest frames", longest < rate * 3 / 1_000)
    }

    // c)

    @Test
    fun `the limiter holds every peak under -1 dBFS with +24 dB`() {
        val rate = 48_000
        val ceiling = 10.0.pow(-1.0 / 20) * 32_768 + 1.0
        val signals = mapOf(
            "sine" to sine(rate, 2, 1_000.0, 0.0, seconds = 2.0),
            "square" to square(rate, 2, 200.0, seconds = 2.0),
            "noise" to noise(rate, 2, seconds = 2.0, amplitude = 1.0, seed = 11),
            // Low tones whose quarter period outlasts the lookahead window (review of З).
            "sine 30 Hz" to sine(rate, 2, 30.0, 0.0, seconds = 2.0),
            "sine 45 Hz" to sine(rate, 2, 45.0, -6.0, seconds = 2.0),
        )
        for ((name, signal) in signals) {
            val processor = configured(rate, 2)
            processor.parameters = SoundParameters(volumeDb = 24)
            val output = run(processor, signal, 2, intArrayOf(4_096))
            val peak = output.maxOf { abs(it.toInt()) }
            assertTrue("$name peak $peak over the ceiling", peak <= ceiling)
            assertEquals("$name final clamp", 0L, processor.clampedSamples)
        }
    }

    @Test
    fun `BL-008 a start or a seek at full boost gives the limiter its dense release at once`() {
        val rate = 48_000
        val tone = sine(rate, 2, 1_000.0, -6.0, seconds = 0.2)
        val processor = configured(rate, 2)
        processor.parameters = SoundParameters(volumeDb = SoundParameters.MAX_VOLUME_DB)
        run(processor, tone, 2, intArrayOf(1_024), end = false)
        assertEquals("start", SoundProcessor.DENSE_LIMITER_RELEASE_MS, processor.limiterReleaseMs, 1e-9)
        // A seek rebuilds nothing but restarts from rest: the release must not fall back to 120 ms.
        processor.flush()
        run(processor, tone, 2, intArrayOf(1_024), end = false)
        assertEquals("seek", SoundProcessor.DENSE_LIMITER_RELEASE_MS, processor.limiterReleaseMs, 1e-9)

        val plain = configured(rate, 2)
        plain.parameters = SoundParameters(volumeDb = 12)
        run(plain, tone, 2, intArrayOf(1_024), end = false)
        assertEquals("+12 dB", SoundProcessor.RELEASE_MS, plain.limiterReleaseMs, 1e-9)
    }

    @Test
    fun `6 dB of limiting on a 1 kHz sine stays under 2 percent THD`() {
        val rate = 48_000
        val processor = configured(rate, 1)
        processor.parameters = SoundParameters(volumeDb = 6)
        val input = sine(rate, 1, 1_000.0, -1.0, seconds = 2.0)
        val output = run(processor, input, 1, intArrayOf(4_096))
        val steady = DoubleArray(rate) { output[rate / 2 + it] / 32_768.0 }
        val fundamental = goertzel(steady, rate, 1_000.0)
        var harmonics = 0.0
        for (h in 2..10) harmonics += goertzel(steady, rate, 1_000.0 * h).pow(2)
        val thd = sqrt(harmonics) / fundamental
        assertTrue("THD $thd", thd <= 0.02)
        assertTrue("limiting happened: ${processor.limitingDb}", processor.limitingDb > 4f)
    }

    // l) (added by the audit session, 12.11.2026)

    @Test
    fun `the full boost on the speaker never breaks`() {
        val rate = 48_000
        val ceiling = 10.0.pow(-1.0 / 20) * 32_768 + 1.0
        val maximum = everythingOn()
        for (level in listOf(-16.0, -36.0)) {
            val speech = speechLike(rate, seconds = 30.0, seed = level.toInt())
            scaleToLufs(speech, rate, level)
            val processor = configured(rate, 1)
            processor.parameters = maximum
            val output = run(processor, speech, 1, intArrayOf(4_096))
            assertEquals(speech.size, output.size)
            val peak = output.maxOf { abs(it.toInt()) }
            assertTrue("$level LUFS: peak $peak over the ceiling", peak <= ceiling)
            assertEquals("$level LUFS: final clamp", 0L, processor.clampedSamples)
            assertTrue("$level LUFS: gain is finite", processor.limitingDb.isFinite())
            var loudest = -200.0
            for (start in 0..output.size - 3 * rate step rate / 2) {
                loudest = maxOf(loudest, referenceLufs(output, rate, start, 3 * rate) + DUAL_MONO_LU)
            }
            // DEC-071: the user asked for more headroom; at +30 dB the dense mode stays under -2 LUFS, and no sample passes the ceiling.
            assertTrue("$level LUFS: loudest short-term $loudest", loudest < -2.0)
        }
    }

    // k)

    @Test
    fun `a minute of 48 kHz stereo with the boost at 12 dB on the speaker takes well under 1_5 s`() {
        val rate = 48_000
        // The configuration this guard has always measured: +12 dB on the speaker route (until DEC-075 +6 dB volume
        // and +6 dB speaker trim, with the tone stages now removed). The dense mode above +12 dB is not under it
        // (NOW.md: the next speed-up candidate).
        val measured = SoundParameters(volumeDb = 12, speakerRoute = true)
        val input = noise(rate, 2, seconds = 60.0, amplitude = 0.3, seed = 9)
        val warm = configured(rate, 2)
        warm.parameters = measured
        run(warm, input.copyOf(rate * 2 * 5), 2, intArrayOf(4_096))
        val processor = configured(rate, 2)
        processor.parameters = measured
        val started = System.nanoTime()
        run(processor, input, 2, intArrayOf(4_096))
        val seconds = (System.nanoTime() - started) / 1e9
        assertTrue("took $seconds s", seconds < 1.5)
    }

    @Test
    fun `R3 the tests' meter shelf matches the published BS_1770 coefficients`() {
        val meter = LoudnessMeter(48_000, 1)
        val b = doubleArrayOf(1.53512485958697, -2.69169618940638, 1.19839281085285)
        val a = doubleArrayOf(1.0, -1.69065929318241, 0.73248077421585)
        for (f in listOf(100.0, 1_000.0, 1_500.0, 2_000.0, 5_000.0)) {
            assertEquals("$f Hz", magnitudeDb(48_000, f, b, a), meter.shelf.magnitudeDb(48_000, f), 0.05)
        }
    }

    private fun magnitudeDb(rate: Int, f: Double, b: DoubleArray, a: DoubleArray): Double {
        val w = 2 * PI * f / rate
        fun eval(c: DoubleArray): Pair<Double, Double> =
            (c[0] + c[1] * cos(-w) + c[2] * cos(-2 * w)) to (c[1] * sin(-w) + c[2] * sin(-2 * w))
        val (nr, ni) = eval(b)
        val (dr, di) = eval(a)
        return 20 * log10(hypot(nr, ni) / hypot(dr, di))
    }

    // Helpers.

    /** The heaviest path: the full boost with its dense mode, on the speaker route. */
    private fun everythingOn() = SoundParameters(volumeDb = SoundParameters.MAX_VOLUME_DB, speakerRoute = true)

    private fun configured(rate: Int, channels: Int) = SoundProcessor().apply {
        configure(AudioProcessor.AudioFormat(rate, channels, C.ENCODING_PCM_16BIT))
        flush()
    }

    private fun run(processor: SoundProcessor, input: ShortArray, channels: Int, splits: IntArray, end: Boolean = true): ShortArray {
        val output = ShortArray(input.size + 4_096 * channels)
        var written = 0
        var position = 0
        var i = 0
        while (position < input.size) {
            val frames = splits[i++ % splits.size]
            val endAt = minOf(input.size, position + frames * channels)
            processor.queueInput(pcm(input.copyOfRange(position, endAt)))
            written = drain(processor, output, written)
            position = endAt
        }
        if (end) {
            processor.queueEndOfStream()
            written = drain(processor, output, written)
        }
        return output.copyOf(written)
    }

    private fun drain(processor: SoundProcessor, into: ShortArray, from: Int): Int {
        var n = from
        val buffer = processor.output.order(ByteOrder.nativeOrder())
        while (buffer.remaining() >= 2) into[n++] = buffer.short
        return n
    }

    private fun pcm(samples: ShortArray): ByteBuffer =
        ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder()).apply {
            asShortBuffer().put(samples)
        }

    private fun sine(rate: Int, channels: Int, frequency: Double, dbfsPeak: Double, seconds: Double): ShortArray {
        val frames = (rate * seconds).toInt()
        val amplitude = 10.0.pow(dbfsPeak / 20) * 32_767
        return ShortArray(frames * channels) { (sin(2 * PI * frequency * (it / channels) / rate) * amplitude).toInt().toShort() }
    }

    private fun square(rate: Int, channels: Int, frequency: Double, seconds: Double): ShortArray {
        val frames = (rate * seconds).toInt()
        return ShortArray(frames * channels) { if (sin(2 * PI * frequency * (it / channels) / rate) >= 0) 32_767 else -32_768 }
    }

    private fun noise(rate: Int, channels: Int, seconds: Double, amplitude: Double, seed: Int): ShortArray {
        val random = java.util.Random(seed.toLong())
        return ShortArray((rate * seconds).toInt() * channels) {
            ((random.nextDouble() * 2 - 1) * amplitude * 32_767).toInt().toShort()
        }
    }

    /** Noise shaped like speech: a 4 Hz syllable envelope with short gaps, lowpassed. */
    private fun speechLike(rate: Int, seconds: Double, seed: Int): ShortArray {
        val random = java.util.Random(seed.toLong())
        var low = 0.0
        return ShortArray((rate * seconds).toInt()) { i ->
            val t = i.toDouble() / rate
            val envelope = (0.5 + 0.5 * sin(2 * PI * 4 * t)).pow(2) * if ((t % 2.3) < 2.0) 1.0 else 0.15
            low += 0.2 * ((random.nextDouble() * 2 - 1) - low)
            (low * envelope * 20_000).toInt().toShort()
        }
    }

    private fun rms(samples: ShortArray, from: Int, count: Int): Double {
        var sum = 0.0
        for (i in from until from + count) sum += samples[i].toDouble() * samples[i]
        return sqrt(sum / count)
    }

    private fun goertzel(x: DoubleArray, rate: Int, frequency: Double): Double {
        var re = 0.0
        var im = 0.0
        for (i in x.indices) {
            val w = 2 * PI * frequency * i / rate
            re += x[i] * cos(w)
            im -= x[i] * sin(w)
        }
        return hypot(re, im) * 2 / x.size
    }

    /** BS.1770 loudness with the standard's own 48 kHz coefficients (other rates: re-derived). */
    private fun referenceLufs(samples: ShortArray, rate: Int, from: Int, count: Int): Double {
        val (b1, a1, b2, a2) = if (rate == 48_000) {
            listOf(
                doubleArrayOf(1.53512485958697, -2.69169618940638, 1.19839281085285),
                doubleArrayOf(1.0, -1.69065929318241, 0.73248077421585),
                doubleArrayOf(1.0, -2.0, 1.0),
                doubleArrayOf(1.0, -1.99004745483398, 0.99007225036621),
            )
        } else {
            error("reference meter is 48 kHz only")
        }
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        var u1 = 0.0; var u2 = 0.0; var v1 = 0.0; var v2 = 0.0
        var sum = 0.0
        for (i in 0 until from + count) {
            val x = samples[i] / 32_768.0
            val y = b1[0] * x + b1[1] * x1 + b1[2] * x2 - a1[1] * y1 - a1[2] * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            val v = b2[0] * y + b2[1] * u1 + b2[2] * u2 - a2[1] * v1 - a2[2] * v2
            u2 = u1; u1 = y; v2 = v1; v1 = v
            if (i >= from) sum += v * v
        }
        return -0.691 + 10 * log10(sum / count)
    }

    private fun scaleToLufs(samples: ShortArray, rate: Int, target: Double) {
        // The reference meter knows 48 kHz only, the one rate the callers use.
        require(rate == 48_000)
        val measured = referenceLufs(samples, rate, 0, samples.size)
        val factor = 10.0.pow((target - measured) / 20)
        for (i in samples.indices) samples[i] = (samples[i] * factor).toInt().coerceIn(-32_768, 32_767).toShort()
    }
}

/** A mono signal played on both sides reads this much louder than measured on one channel (BS.1770). */
private const val DUAL_MONO_LU = 3.0103
