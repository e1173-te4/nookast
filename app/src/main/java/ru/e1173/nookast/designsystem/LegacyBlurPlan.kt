package ru.e1173.nookast.designsystem

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The arithmetic of [legacyGlass]: how far the content is shrunk and which Gaussian runs at that
 * size, so the glass blurs as much as Haze's RenderEffect does on Android 12 and newer.
 *
 * The content is drawn at half size, then halved [levels] - 1 more times by plain bilinear
 * halvings. At the smallest size a separable Gaussian of [taps] per axis does the rest of the blur,
 * at least 2 px of its own, so the coarse cells blend into each other and scrolled
 * text glides instead of jumping from cell to cell as it did in 1.2.7, which only scaled the 2×2
 * boxes back up. One bilinear scale-up brings it back. Each Gaussian tap past the centre covers two
 * neighbouring pixels: it sits between them, nearer the heavier one, and the GPU's bilinear filter
 * mixes the two in their weights (checked on the Android 11 emulator, 11.12.2026: a 1 px line drawn
 * half a pixel over came out as two pixels of 127). That halves the taps per axis.
 *
 * Every tap is a layer that points at the layer before it, and the renderer walks the whole tree
 * under a layer, the screen content included, once for every way down to it. So the walks multiply
 * along the chain: a halving costs one, the Gaussian [references] (one tap across times one down).
 * Tent halvings of five taps each made it 5³ times more on the head unit and 40 ms a frame (1.2.8
 * plan, section 2), so there are none.
 *
 * Each pass averages its taps by drawing them one over another: tap k with [alphas] k over the mean
 * of the taps before it gives the weighted mean of all of them.
 */
internal class LegacyBlurPlan private constructor(
    /** The blur the plan aims at, as a Gaussian sigma in px of the screen. */
    val sigma: Float,
    /** The content is blurred at 1 / 2^levels of its size. */
    val levels: Int,
    /** The Gaussian's own sigma, in px of the smallest level. */
    val levelSigma: Float,
    /** The Gaussian per pixel, from the centre outwards, summing to 1 over both sides. */
    val kernel: FloatArray,
    /** Offsets of the Gaussian taps, in px of the smallest level, in the order they are drawn. */
    val taps: FloatArray,
    /** Weight of each tap in the mean, summing to 1. */
    val weights: FloatArray,
    /** Alpha of each tap over the ones drawn before it. */
    val alphas: FloatArray,
) {
    /** How much smaller the blurred image is than the glass. */
    val scale: Int get() = 1 shl levels

    /** How many times the renderer walks the content under this glass each frame: taps across × down. */
    val references: Int get() = taps.size * taps.size

    companion object {
        /** Haze's RenderEffect on Android 12 and newer takes this sigma for a radius (Skia). */
        fun sigmaOf(radiusPx: Float): Float = if (radiusPx <= 0f) 0f else RADIUS_TO_SIGMA * radiusPx + SIGMA_BIAS

        fun forRadius(radiusPx: Float): LegacyBlurPlan {
            val sigma = sigmaOf(radiusPx)
            val variance = sigma * sigma
            // The deepest level that still leaves the Gaussian a few pixels of its own: smaller
            // levels would leave too little to smooth the final scale-up.
            var levels = 1
            while (levels < MAX_LEVELS && levelSigma(variance, levels + 1) >= MIN_LEVEL_SIGMA) levels++
            val own = levelSigma(variance, levels)
            val reach = ceil(own * TAP_REACH).toInt().coerceIn(0, MAX_TAP_REACH)
            val weights = FloatArray(reach + 1) { i -> if (own > 0f) exp(-(i * i) / (2f * own * own)) else if (i == 0) 1f else 0f }
            val sum = weights[0] + 2f * (1..reach).sumOf { weights[it].toDouble() }.toFloat()
            val kernel = FloatArray(weights.size) { weights[it] / sum }
            // Pixels 1 and 2, 3 and 4 and so on share a tap; an odd last pixel keeps its own.
            val sideOffsets = ArrayList<Float>()
            val sideWeights = ArrayList<Float>()
            var i = 1
            while (i <= reach) {
                if (i < reach) {
                    val pair = kernel[i] + kernel[i + 1]
                    sideOffsets += (i * kernel[i] + (i + 1) * kernel[i + 1]) / pair
                    sideWeights += pair
                } else {
                    sideOffsets += i.toFloat()
                    sideWeights += kernel[i]
                }
                i += 2
            }
            // The centre first, so the first tap covers the whole layer, then from the edge inwards:
            // the larger weights come last, which keeps the 8-bit rounding of the blend small.
            val taps = FloatArray(sideOffsets.size * 2 + 1)
            val tapWeights = FloatArray(taps.size)
            tapWeights[0] = kernel[0]
            var index = 1
            for (side in sideOffsets.indices.reversed()) {
                taps[index] = -sideOffsets[side]
                tapWeights[index++] = sideWeights[side]
                taps[index] = sideOffsets[side]
                tapWeights[index++] = sideWeights[side]
            }
            return LegacyBlurPlan(sigma, levels, own, kernel, taps, tapWeights, runningAlphas(tapWeights))
        }

        /** Alphas that blend taps of these weights, drawn in order, into their weighted mean. */
        fun runningAlphas(weights: FloatArray): FloatArray {
            var sum = 0f
            return FloatArray(weights.size) { i ->
                sum += weights[i]
                if (sum > 0f) weights[i] / sum else 0f
            }
        }

        /**
         * The variance, in screen px², the passes other than the Gaussian already add: drawing the
         * content at half size (a box of 2 px), each bilinear halving (two taps of the level above per
         * axis) and the bilinear scale-up at the end (a tent of one cell).
         */
        fun prefilterVariance(levels: Int): Float {
            var variance = 1f / 3f
            for (level in 2..levels) variance += HALVING_VARIANCE * (1 shl (2 * (level - 1)))
            variance += (1 shl (2 * levels)) / 6f
            return variance
        }

        private fun levelSigma(variance: Float, levels: Int): Float =
            sqrt(max(variance - prefilterVariance(levels), 0f)) / (1 shl levels)

        private const val RADIUS_TO_SIGMA = 0.57735f
        private const val SIGMA_BIAS = 0.5f
        private const val HALVING_VARIANCE = 0.25f
        private const val MAX_LEVELS = 4

        // Skia also halves until the sigma left is 2 to 4 px.
        private const val MIN_LEVEL_SIGMA = 2f
        private const val TAP_REACH = 2.5f

        // Ten pixels a side make 11 paired taps and 121 walks of the content: a level holds a sigma
        // of up to about 4 px, so this cuts the kernel at 2.4 sigma at worst.
        private const val MAX_TAP_REACH = 10
    }
}
