package ru.e1173.nookast.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * What the sound processor does now (audio rework З, DEC-060; DEC-071; volume boost only since DEC-075):
 * one immutable snapshot, replaced as a whole from the main thread and read by the playback thread once
 * per 32 frames.
 */
data class SoundParameters(
    /** «Volume boost» of the playing podcast, 0…+30 dB. */
    val volumeDb: Int = 0,
    /** The sole output is the built-in speaker (and not the wide in-vehicle profile): a boost there skips the low end. */
    val speakerRoute: Boolean = false,
) {
    /** Anything changes the sound; off, the output is the input, bit for bit. */
    val active: Boolean
        get() = volumeDb > 0

    fun normalized(): SoundParameters = copy(volumeDb = volumeDb.coerceIn(0, MAX_VOLUME_DB))

    companion object {
        /** +30 dB for very quiet recordings (DEC-071; +24 in 1.2.5). */
        const val MAX_VOLUME_DB = 30
    }
}

/**
 * The app's own sound processing (audio rework З, DEC-060; DEC-071; DEC-075), in Media3's chain right
 * after the voice tee. 16-bit PCM with one or two channels at any rate; any other format passes through
 * and [supported] turns false.
 *
 * Order: the speaker high-pass (built-in speaker with a boost) → the podcast's volume boost (at most
 * +30 dB) → density above +12 dB (high-pass, fast compressor, 2× oversampled soft clip) → limiter.
 *
 * A change of the boost never reconfigures or flushes: every value ramps (40 ms; route 100 ms). The
 * lookahead line is always in the path, so switching never jumps: with the boost off the output is the
 * input bit for bit, and every frame that goes in comes out, the last ones at the end of the stream.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class SoundProcessor : BaseAudioProcessor() {
    /** Normalised on the way in, so the playback thread reads it without copying. */
    @Volatile
    var parameters: SoundParameters = SoundParameters()
        set(value) {
            field = value.normalized()
        }

    /** False while the current format cannot be processed («Not available for this episode»). */
    @Volatile
    var supported: Boolean = true
        private set

    /** The limiter's gain reduction in dB, smoothed over 300 ms, for the boost controls. */
    @Volatile
    var limitingDb: Float = 0f
        private set

    /** Tests only: the density stage off, as in 1.2.5. */
    internal var densityEnabled = true

    internal var configures = 0
        private set
    internal var flushes = 0
        private set

    /** Samples the final clamp had to catch; the limiter is built so that it never does. */
    internal var clampedSamples = 0L
        private set

    /** Tests only: the release time last given to the limiter. */
    internal var limiterReleaseMs = RELEASE_MS
        private set

    private var rate = 0
    private var channels = 0
    private var delay = 0
    private lateinit var raw: ShortArray
    private var rawHead = 0
    private var held = 0

    private lateinit var limiter: PeakLimiter
    private lateinit var speakerHighPass: Biquad
    private lateinit var denseHighPass: Biquad
    private lateinit var clipper: SoftClipper
    private lateinit var denseLevel: Follower

    private val frame = DoubleArray(2)
    private val limited = DoubleArray(2)

    // Ramped values, advanced once per block.
    private val wet = Ramp(0.0)
    private val speakerHpMix = Ramp(0.0)
    private val volume = Ramp(0.0)
    private val density = Ramp(0.0)
    private val chainRamps = arrayOf(speakerHpMix, volume, density)

    private var blockLeft = 0
    private var gainStep = 0.0
    private var gainNow = 1.0
    private var processing = false

    // Density (DEC-071).
    private var denseReductionDb = 0.0
    private var denseAttack = 0.0
    private var denseRelease = 0.0

    private var limitingSmoothing = 0.0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        configures++
        val fits = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT &&
            inputAudioFormat.channelCount in 1..2 &&
            inputAudioFormat.sampleRate > 0
        supported = fits
        return if (fits) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    }

    override fun onFlush() {
        flushes++
        val format = inputAudioFormat
        // Unsupported formats pass through untouched: nothing to build for them (review of З).
        if (format == AudioProcessor.AudioFormat.NOT_SET || !supported) return
        if (format.sampleRate != rate || format.channelCount != channels) allocate(format.sampleRate, format.channelCount)
        // A seek: the held frames belong to the old position; the gain stays.
        raw.fill(0)
        rawHead = 0
        held = 0
        limiter.reset()
        resetFilters()
        blockLeft = 0
        // Nothing is heard yet after a start or a seek: begin at the wanted mix instead of fading
        // in from the original, which may itself be over the limiter's ceiling.
        wet.snap(if (parameters.active) 1.0 else 0.0)
        processing = false
    }

    override fun onReset() {
        rate = 0
        channels = 0
        processing = false
        wet.snap(0.0)
    }

    private fun allocate(sampleRate: Int, channelCount: Int) {
        rate = sampleRate
        channels = channelCount
        val limiterDelay = (sampleRate * LOOKAHEAD_MS / 1_000.0).roundToInt().coerceAtLeast(1)
        // The original waits as long as the processed sound: the limiter's lookahead and the clipper's filters.
        delay = limiterDelay + SoftClipper.LATENCY
        raw = ShortArray(delay * channels)
        limiter = PeakLimiter(sampleRate, channels, limiterDelay, CEILING_DB, RELEASE_MS)
        speakerHighPass = Biquad(channels).apply { highPass(sampleRate, SPEAKER_HP_HZ) }
        denseHighPass = Biquad(channels).apply { highPass(sampleRate, DENSE_HP_HZ) }
        clipper = SoftClipper(channels, dbToGain(CEILING_DB), CLIP_KNEE_DB)
        denseLevel = Follower(sampleRate, DENSE_ATTACK_MS, DENSE_RELEASE_MS)
        denseAttack = 1 - exp(-1.0 / (DENSE_ATTACK_MS / 1_000.0 * sampleRate))
        denseRelease = 1 - exp(-1.0 / (DENSE_RELEASE_MS / 1_000.0 * sampleRate))
        limitingSmoothing = 1 - exp(-BLOCK.toDouble() / (LIMITING_DISPLAY_MS / 1_000.0 * sampleRate))
    }
    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val bytesPerFrame = 2 * channels
        val frames = inputBuffer.remaining() / bytesPerFrame
        val emitted = (frames - (delay - held)).coerceAtLeast(0)
        val output = replaceOutputBuffer(emitted * bytesPerFrame)
        inputBuffer.order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            for (c in 0 until channels) input[c] = inputBuffer.short
            val emit = held == delay
            step(output, emit)
            if (!emit) held++
        }
        inputBuffer.position(inputBuffer.limit())
        output.flip()
    }

    override fun onQueueEndOfStream() {
        // The last frames still in the lookahead line come out: frames out = frames in. Silence
        // pushes them through; when fewer than the line were ever written, the first pushes only
        // fill it, so the original and the limited path stay aligned.
        if (rate == 0 || held == 0) return
        val output = replaceOutputBuffer(held * 2 * channels)
        val skip = delay - held
        input.fill(0)
        for (i in 0 until delay) step(output, emit = i >= skip)
        held = 0
        output.flip()
    }

    /** One frame from [input] in; when [emit], the frame leaving the line goes to [output]. */
    private fun step(output: ByteBuffer, emit: Boolean) {
        if (blockLeft == 0) startBlock()
        blockLeft--
        for (c in 0 until channels) frame[c] = input[c] / FULL_SCALE
        if (processing) {
            process()
            gainNow += gainStep
        } else {
            for (c in 0 until channels) frame[c] = clipper.bypass(c, frame[c])
            limiter.process(frame, limited)
        }
        val w = wet.value
        val base = rawHead * channels
        for (c in 0 until channels) {
            // The original frame leaving the line now, before this one takes its place.
            val original = raw[base + c]
            raw[base + c] = input[c]
            if (!emit) continue
            if (w == 0.0) {
                output.putShort(original)
            } else {
                var y = limited[c]
                if (abs(y) > limiter.ceiling + CLAMP_TOLERANCE) {
                    clampedSamples++
                    y = if (y > 0) limiter.ceiling else -limiter.ceiling
                }
                val mixed = original + w * (y * FULL_SCALE - original)
                output.putShort(mixed.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
        }
        rawHead = if (rawHead + 1 == delay) 0 else rawHead + 1
    }

    private val input = ShortArray(2)

    private fun process() {
        // The built-in speaker cannot play the low end: with a boost it only eats the headroom.
        val sp = speakerHpMix.value
        for (c in 0 until channels) {
            var x = frame[c]
            val speaker = speakerHighPass.process(c, x)
            if (sp > 0.0) x += sp * (speaker - x)
            frame[c] = x * gainNow
        }
        dense()
        limiter.process(frame, limited)
    }

    /** Above +12 dB (DEC-071): a high-pass frees headroom, a fast compressor packs, a soft clip rounds the peaks. */
    private fun dense() {
        val k = density.value
        if (k <= 0.0) {
            // No density, no bend: the clipper is a plain delay of the same length (1.2.6 speed fix).
            clipper.amount = 0.0
            for (c in 0 until channels) frame[c] = clipper.process(c, frame[c])
            return
        }
        var power = 0.0
        for (c in 0 until channels) {
            val hp = denseHighPass.process(c, frame[c])
            frame[c] += k * (hp - frame[c])
            power += frame[c] * frame[c]
        }
        val levelDb = 10 * log10(denseLevel.add(power / channels) + 1e-15)
        val slope = k * (1 - 1 / DENSE_RATIO)
        val over = levelDb - DENSE_THRESHOLD_DB
        val target = when {
            2 * over < -DENSE_KNEE_DB -> 0.0
            2 * abs(over) <= DENSE_KNEE_DB -> -slope * (over + DENSE_KNEE_DB / 2) * (over + DENSE_KNEE_DB / 2) / (2 * DENSE_KNEE_DB)
            else -> -slope * over
        }
        denseReductionDb += (if (target < denseReductionDb) denseAttack else denseRelease) * (target - denseReductionDb)
        // Make-up: what the compressor took from the loud parts comes back as density; the limiter keeps the peaks.
        val g = dbToGain(denseReductionDb + slope * (CEILING_DB - DENSE_THRESHOLD_DB) * DENSE_MAKEUP_SHARE)
        clipper.amount = k
        for (c in 0 until channels) frame[c] = clipper.process(c, frame[c] * g)
    }

    /** Once per [BLOCK] frames: read the snapshot, aim and advance the ramps. */
    private fun startBlock() {
        blockLeft = BLOCK
        val p = parameters
        val rampFrames = rampFrames(RAMP_MS)
        val routeFrames = rampFrames(ROUTE_RAMP_MS)
        val active = p.active
        wet.aim(if (active) 1.0 else 0.0, rampFrames)
        // Before the first frame has left the line since a start or seek nothing was heard: no fade.
        if (held < delay) wet.snap(wet.target)
        volume.aim(p.volumeDb.toDouble(), rampFrames)
        speakerHpMix.aim(if (p.speakerRoute && p.volumeDb > 0) 1.0 else 0.0, routeFrames)
        // Density follows the boost above +12 dB.
        density.aim(if (densityEnabled) ((p.volumeDb - DENSE_FROM_DB) / (SoundParameters.MAX_VOLUME_DB - DENSE_FROM_DB)).coerceIn(0.0, 1.0) else 0.0, rampFrames)

        val wasProcessing = processing
        wet.advance()
        // While the boost is on, or fading out, the chain keeps running.
        processing = active || wet.value > 0.0
        if (processing && !wasProcessing) {
            // Coming out of rest: the chain starts clean under the crossfade (audit of З, R6).
            resetFilters()
            for (ramp in chainRamps) ramp.snap(ramp.target)
            // The snap skips density.advance() below, so the limiter release catches up here (BL-008).
            setLimiterRelease()
            gainNow = totalGain()
        }
        speakerHpMix.advance()
        volume.advance()
        if (density.advance()) setLimiterRelease()
        val next = totalGain()
        gainStep = (next - gainNow) / BLOCK
        // Limiting shown under the boost, smoothed over 300 ms.
        limitingDb += ((-gainToDb(limiter.gain)).toFloat() - limitingDb) * limitingSmoothing.toFloat()
    }

    /** The limiter's release follows density: 120 ms up to +12 dB, 60 ms at the top (DEC-071). */
    private fun setLimiterRelease() {
        limiterReleaseMs = RELEASE_MS - (RELEASE_MS - DENSE_LIMITER_RELEASE_MS) * density.value
        limiter.setRelease(limiterReleaseMs)
    }

    private fun totalGain(): Double = dbToGain(minOf(volume.value, MAX_TOTAL_GAIN_DB))

    private fun rampFrames(ms: Double): Int = (rate * ms / 1_000.0).roundToInt().coerceAtLeast(1)

    private fun resetFilters() {
        if (rate == 0) return
        speakerHighPass.reset()
        denseHighPass.reset()
        clipper.reset()
        denseLevel.reset()
        denseReductionDb = 0.0
    }

    /** A value that moves to its target in a straight line over a given number of frames. */
    private class Ramp(initial: Double) {
        var value = initial
            private set
        var target = initial
            private set
        private var step = 0.0

        fun aim(newTarget: Double, frames: Int) {
            if (newTarget == target) return
            target = newTarget
            step = abs(target - value) / maxOf(1, frames / BLOCK)
        }

        fun snap(to: Double) {
            value = to
            target = to
        }

        fun advance(): Boolean {
            if (value == target) return false
            value = if (abs(target - value) <= step) target else value + if (target > value) step else -step
            return true
        }
    }

    companion object {
        const val LOOKAHEAD_MS = 5.0
        const val CEILING_DB = -1.0
        const val RELEASE_MS = 120.0
        const val BLOCK = 32
        const val RAMP_MS = 40.0
        const val ROUTE_RAMP_MS = 100.0

        /** The volume slider's +30 dB. */
        const val MAX_TOTAL_GAIN_DB = 30.0
        const val FULL_SCALE = 32_768.0
        private const val CLAMP_TOLERANCE = 1e-9
        private const val LIMITING_DISPLAY_MS = 300.0

        const val SPEAKER_HP_HZ = 140.0

        // Density above +12 dB (DEC-071).
        const val DENSE_FROM_DB = 12.0
        const val DENSE_HP_HZ = 90.0
        private const val DENSE_ATTACK_MS = 2.5
        private const val DENSE_RELEASE_MS = 75.0
        const val DENSE_RATIO = 4.0
        const val DENSE_THRESHOLD_DB = -14.0
        const val DENSE_KNEE_DB = 6.0
        const val CLIP_KNEE_DB = 2.5
        const val DENSE_LIMITER_RELEASE_MS = 60.0
        const val DENSE_MAKEUP_SHARE = 1.0
    }
}
