package ru.e1173.nookast.designsystem

import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/** 1.2.8 plan, section 2: the arithmetic of the Android 11 glass and the gate of endless animations. */
class LegacyBlurPlanTest {

    /** Blends values one over another with these alphas, as the GPU does with SrcOver on an opaque layer. */
    private fun blend(values: FloatArray, alphas: FloatArray): Float {
        var acc = 0f
        for (i in values.indices) acc = acc * (1f - alphas[i]) + values[i] * alphas[i]
        return acc
    }

    /** The blur the whole chain gives, as a sigma in screen px. */
    private fun realizedSigma(plan: LegacyBlurPlan): Float {
        var gaussian = 0f
        for (i in 1 until plan.kernel.size) gaussian += 2f * plan.kernel[i] * i * i
        val scale = plan.scale.toFloat()
        return sqrt(LegacyBlurPlan.prefilterVariance(plan.levels) + gaussian * scale * scale)
    }

    @Test
    fun runningAlphasBlendIntoTheWeightedMean() {
        val weights = floatArrayOf(0.4f, 0.05f, 0.05f, 0.2f, 0.2f, 0.1f)
        val values = floatArrayOf(10f, 200f, 30f, 90f, 0f, 255f)
        val expected = weights.indices.sumOf { (weights[it] * values[it]).toDouble() } / weights.sum()
        assertEquals(expected.toFloat(), blend(values, LegacyBlurPlan.runningAlphas(weights)), 1e-3f)
    }

    @Test
    fun everyPlanStartsWithAFullCentreTapAndIsSymmetric() {
        for (radius in listOf(1f, 6f, 18f, 27f, 28f, 42f, 74f, 120f, 400f)) {
            val plan = LegacyBlurPlan.forRadius(radius)
            assertEquals("centre first at $radius", 0f, plan.taps[0], 0f)
            assertEquals("the first tap covers the layer at $radius", 1f, plan.alphas[0], 0f)
            assertTrue(plan.alphas.all { it > 0f && it <= 1f })
            assertEquals(1f, plan.weights.sum(), 1e-4f)
            assertEquals(0f, plan.taps.sum(), 1e-4f)
            assertTrue("levels at $radius", plan.levels in 1..4)
            assertTrue("taps at $radius: ${plan.taps.size}", plan.taps.size <= 17)
        }
    }

    @Test
    fun pairedTapsSplitBackIntoTheKernel() {
        // The bilinear filter gives a tap at i + f the weights 1 - f and f of pixels i and i + 1.
        for (radius in listOf(18f, 27f, 28f, 42f, 49f, 74f, 120f)) {
            val plan = LegacyBlurPlan.forRadius(radius)
            val split = FloatArray(plan.kernel.size + 1)
            for (i in plan.taps.indices) {
                val offset = plan.taps[i]
                if (offset < 0f) continue
                val pixel = offset.toInt()
                val f = offset - pixel
                split[pixel] += plan.weights[i] * (1f - f)
                split[pixel + 1] += plan.weights[i] * f
            }
            for (p in plan.kernel.indices) assertEquals("pixel $p at $radius", plan.kernel[p], split[p], 1e-5f)
        }
    }

    @Test
    fun theChainBlursAsMuchAsRenderEffect() {
        // Head unit (28 and 18 dp at 240 dpi), its emulator at 160 dpi, a phone at 420 dpi.
        for (radius in listOf(18f, 27f, 28f, 42f, 49f, 56f, 74f, 112f)) {
            val plan = LegacyBlurPlan.forRadius(radius)
            val realized = realizedSigma(plan)
            assertEquals("sigma at $radius px", plan.sigma, realized, plan.sigma * 0.08f)
        }
    }

    @Test
    fun theHeadUnitGetsFewLayers() {
        // The bars: 28 dp at 240 dpi. 1.2.7 used 5 halvings and 4 doublings, 9 layers and the glass.
        val bars = LegacyBlurPlan.forRadius(42f)
        assertEquals(3, bars.levels)
        assertEquals(9, bars.taps.size)
        assertEquals(81, bars.references)
        // The top glass: 18 dp.
        val top = LegacyBlurPlan.forRadius(27f)
        assertEquals(2, top.levels)
        assertTrue(top.levelSigma >= 2f)
    }

    @Test
    fun theRendererWalksTheContentAHundredTimesAtMost() {
        // Every radius up to 28 dp at 640 dpi. Tent halvings made it 36 125 walks for a bar on the
        // head unit and 40 ms of every frame in the renderer.
        for (radius in (2..160).map { it.toFloat() } + 55.5f + 56f) {
            val plan = LegacyBlurPlan.forRadius(radius)
            assertTrue("$radius px: ${plan.references}", plan.references <= 121)
        }
    }

    @Test
    fun aStrongerRadiusBlursMore() {
        var last = 0f
        for (radius in 2..160 step 2) {
            val sigma = realizedSigma(LegacyBlurPlan.forRadius(radius.toFloat()))
            assertTrue("$radius px: $sigma after $last", sigma >= last * 0.97f)
            last = sigma
        }
    }

    @Test
    fun endlessMotionRunsOnlyWhenResumedAndAllowed() {
        assertTrue(endlessMotionAllowed(reduced = false, powerSave = false, lifecycle = Lifecycle.State.RESUMED))
        assertFalse(endlessMotionAllowed(reduced = false, powerSave = false, lifecycle = Lifecycle.State.STARTED))
        assertFalse(endlessMotionAllowed(reduced = false, powerSave = false, lifecycle = Lifecycle.State.CREATED))
        assertFalse(endlessMotionAllowed(reduced = true, powerSave = false, lifecycle = Lifecycle.State.RESUMED))
        assertFalse(endlessMotionAllowed(reduced = false, powerSave = true, lifecycle = Lifecycle.State.RESUMED))
    }
}
