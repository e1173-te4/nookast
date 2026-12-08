package ru.e1173.nookast.player

import kotlin.math.log10
import kotlin.math.pow

/**
 * ITU-R BS.1770 loudness for the tests (the processor stopped measuring it with DEC-075): K-weighting
 * (the usual high-shelf and RLB high-pass pair), mean square over 100 ms sub-blocks, momentary over
 * 400 ms and short-term over 3 s.
 */
internal class LoudnessMeter(private val sampleRate: Int, private val channels: Int) {
    // BS.1770 publishes the shelf as pole frequency 1681.97 Hz, Q 0.70718, +4 dB; the RBJ high shelf
    // reaches the same response at f0 / 10^(G/80) ≈ 1499.1 Hz (audit of З: 0.44 dB off at 1.5 kHz before).
    internal val shelf = Biquad(channels).apply {
        highShelf(sampleRate, SHELF_POLE_HZ / 10.0.pow(SHELF_GAIN_DB / 80), SHELF_Q, SHELF_GAIN_DB)
    }
    private val rlb = Biquad(channels).apply { highPass(sampleRate, 38.13547087602444, 0.5003270373238773) }
    private val blockFrames = (sampleRate / 10).coerceAtLeast(1)
    private val blocks = DoubleArray(SHORT_TERM_BLOCKS)
    private var next = 0

    /** Sub-blocks since the last restart, capped at the short-term window. */
    var filled = 0
        private set
    private var frames = 0
    private var sum = 0.0

    /** Called once per frame per channel in order; returns true when a 100 ms sub-block closed. */
    fun add(channel: Int, x: Double): Boolean {
        val k = rlb.process(channel, shelf.process(channel, x))
        sum += k * k
        if (channel != channels - 1) return false
        frames++
        if (frames < blockFrames) return false
        // A one-channel source is measured as dual mono: the phone plays it on both sides, and BS.1770
        // sums channel energies, so it would read 3 LU low (audit of З).
        blocks[next] = sum / frames * if (channels == 1) 2.0 else 1.0
        next = (next + 1) % SHORT_TERM_BLOCKS
        if (filled < SHORT_TERM_BLOCKS) filled++
        frames = 0
        sum = 0.0
        return true
    }

    /** Loudness of the last [count] sub-blocks in LUFS, or [SILENT_LUFS] without them. */
    fun loudness(count: Int): Double {
        val n = minOf(count, filled)
        if (n == 0) return SILENT_LUFS
        var energy = 0.0
        for (i in 1..n) energy += blocks[(next - i + SHORT_TERM_BLOCKS) % SHORT_TERM_BLOCKS]
        return lufs(energy / n)
    }

    /** The window restarts (a seek, a new episode); the filters keep running. */
    fun restartWindow() {
        filled = 0
        frames = 0
        sum = 0.0
    }

    fun reset() {
        shelf.reset()
        rlb.reset()
        restartWindow()
    }

    companion object {
        const val MOMENTARY_BLOCKS = 4
        private const val SHELF_POLE_HZ = 1_681.974450955533
        private const val SHELF_Q = 0.7071752369554196
        private const val SHELF_GAIN_DB = 3.999843853973347
        const val SHORT_TERM_BLOCKS = 30
        const val SILENT_LUFS = -120.0

        fun lufs(meanSquare: Double): Double =
            if (meanSquare <= 1e-12) SILENT_LUFS else -0.691 + 10 * log10(meanSquare)
    }
}
