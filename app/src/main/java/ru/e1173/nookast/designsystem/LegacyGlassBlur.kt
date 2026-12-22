@file:OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)

package ru.e1173.nookast.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.traverseAncestors
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.chrisbanes.haze.HazeArea
import dev.chrisbanes.haze.HazeSourceNode
import dev.chrisbanes.haze.HazeState
import kotlin.math.ceil

/**
 * Frosted glass for Android 11 and older, where there is no RenderEffect (API 31) and no AGSL
 * (API 33).
 *
 * Haze blurs there through RenderScript: it copies the content into a Surface, blurs it on a
 * background thread and shows the result one or more frames later. On a wide Android 11 screen the
 * blur under the mini-player trailed the scrolling list and the status bar band flickered (user,
 * 7.12.2026). This glass blurs the same Haze source layers on the GPU within the frame, by drawing
 * offscreen layers into each other, so the blur moves with the content.
 *
 * The passes follow [LegacyBlurPlan]: the content at half size, plain halvings down to 1/4 or 1/8 on the head unit (1/16 at most),
 * a separable Gaussian there and one scale-up. The 1.2.7 glass halved the same way but scaled back
 * up level by level with no blur of its own; scrolled text then jumped between the coarse cells and
 * the blur came out in patches (user, 11.12.2026). Here a glass holds [LegacyBlurPlan.levels] + 2
 * offscreen layers (1.2.7: about twice as many) plus the light tap layers, records them again only
 * when its geometry changes, and releases them when the activity stops. The renderer frees a
 * layer still drawn by the parent once the parent records again, at the first frame after the start.
 */
internal fun Modifier.legacyGlass(
    state: HazeState,
    background: Color,
    tint: Color,
    blurRadius: Dp,
    mask: Brush?,
    alpha: Float,
): Modifier = this then LegacyGlassElement(state, background, tint, blurRadius, mask, alpha)

private data class LegacyGlassElement(
    val state: HazeState,
    val background: Color,
    val tint: Color,
    val blurRadius: Dp,
    val mask: Brush?,
    val alpha: Float,
) : ModifierNodeElement<LegacyGlassNode>() {
    override fun create() = LegacyGlassNode(this)

    override fun update(node: LegacyGlassNode) = node.update(this)

    override fun InspectorInfo.inspectableProperties() {
        name = "legacyGlass"
    }
}

private class LegacyGlassNode(private var spec: LegacyGlassElement) :
    Modifier.Node(),
    DrawModifierNode,
    GlobalPositionAwareModifierNode,
    CompositionLocalConsumerModifierNode {

    override val shouldAutoInvalidate: Boolean = false

    private var positionOnScreen = Offset.Unspecified

    // The context that made the layers; onDetach and the lifecycle observer may not read
    // composition locals.
    private var graphicsContext: GraphicsContext? = null
    private var lifecycle: Lifecycle? = null
    private var stopped = false

    // The chain, built for one radius and size: the content at half size, the smaller levels, the
    // two Gaussian passes, and the glass itself. The tap layers only point at the layer before.
    private var plan: LegacyBlurPlan? = null
    private var builtRadius = -1f
    private var builtSize = Size.Unspecified
    private var builtSpec: LegacyGlassElement? = null
    private var capture: GraphicsLayer? = null
    private val levels = ArrayList<GraphicsLayer>()
    private val taps = ArrayList<GraphicsLayer>()
    private var horizontal: GraphicsLayer? = null
    private var vertical: GraphicsLayer? = null
    private var glass: GraphicsLayer? = null
    private var margin = 0f

    // Read by [recordCapture]; filled in draw() without allocating.
    private val visible = ArrayList<HazeArea>()
    private var origin = Offset.Zero
    private var ceiling = Float.NaN

    private val observer = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_STOP -> {
                stopped = true
                releaseLayers()
            }
            Lifecycle.Event.ON_START -> if (stopped) {
                stopped = false
                if (isAttached) invalidateDraw()
            }
            else -> Unit
        }
    }

    fun update(next: LegacyGlassElement) {
        if (next == spec) return
        // Another state has other sources: find the one this glass sits in again.
        if (next.state != spec.state) ceiling = Float.NaN
        spec = next
        invalidateDraw()
    }

    // Read on the first draw, not in onAttach, where lint flags locals that may change later.
    private fun ContentDrawScope.attachOnce(): GraphicsContext {
        if (lifecycle == null) {
            lifecycle = currentValueOf(LocalLifecycleOwner).lifecycle.also {
                stopped = !it.currentState.isAtLeast(Lifecycle.State.STARTED)
                it.addObserver(observer)
            }
        }
        return graphicsContext ?: currentValueOf(LocalGraphicsContext).also { graphicsContext = it }
    }

    override fun onDetach() {
        lifecycle?.removeObserver(observer)
        lifecycle = null
        releaseLayers()
        graphicsContext = null
        positionOnScreen = Offset.Unspecified
        ceiling = Float.NaN
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val position = coordinates.positionOnScreen()
        if (position != positionOnScreen) {
            positionOnScreen = position
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val context = attachOnce()
        if (stopped || positionOnScreen.isUnspecified || size.minDimension < 1f || spec.alpha <= 0f) {
            drawContent()
            return
        }
        origin = positionOnScreen
        collectSources()
        val radiusPx = with(currentValueOf(LocalDensity)) { spec.blurRadius.toPx() }
        if (radiusPx != builtRadius || size != builtSize || glass == null) build(context, radiusPx)
        val glass = glass ?: return drawContent()
        val built = builtSpec
        if (built != null && built !== spec && built.drawsLike(spec)) {
            // A fade only changes the alpha: the recording stays.
            glass.alpha = spec.alpha
            builtSpec = spec
        } else if (built !== spec) {
            recordGlass(glass)
        }
        // The sources are drawn again on every draw: this is what lets the chain follow them.
        capture?.let { it.record(this, layoutDirection, it.size, recordCapture) }
        drawLayer(glass)
        drawContent()
    }

    /** The sources this glass blurs, lowest first, in [visible]. */
    private fun collectSources() {
        // A glass inside a source of its own state must not draw that source (or anything above
        // it), as Haze's own effect does not: it would draw itself. The ancestors stay while attached.
        if (ceiling.isNaN()) {
            var found = Float.POSITIVE_INFINITY
            traverseAncestors(SourceTraverseKey) { node ->
                val source = node as? HazeSourceNode
                if (source != null && source.state == spec.state) {
                    found = source.zIndex
                    false
                } else {
                    true
                }
            }
            ceiling = found
        }
        visible.clear()
        val areas = spec.state.areas
        for (i in areas.indices) {
            val area = areas[i]
            if (area.zIndex >= ceiling || area.contentLayer?.isReleased != false || !area.positionOnScreen.isSpecified) continue
            var at = visible.size
            while (at > 0 && visible[at - 1].zIndex > area.zIndex) at--
            visible.add(at, area)
        }
    }

    private val recordCapture: DrawScope.() -> Unit = {
        if (spec.background.isSpecified) drawRect(spec.background)
        scale(HALF, HALF, pivot = Offset.Zero) {
            for (i in visible.indices) {
                val area = visible[i]
                val content = area.contentLayer ?: continue
                val at = area.positionOnScreen - origin
                translate(at.x + margin, at.y + margin) { drawLayer(content) }
            }
        }
    }

    /** Builds the chain for this radius and size; the margin lets the edge blur in what lies just outside. */
    private fun ContentDrawScope.build(context: GraphicsContext, radiusPx: Float) {
        releaseLayers()
        val plan = LegacyBlurPlan.forRadius(radiusPx).also { plan = it }
        // The Gaussian reaches about 2.5 sigma: the edge mixes in what lies that far outside.
        margin = ceil(plan.sigma * EDGE_REACH)
        val captureSize = IntSize(
            ceil((size.width + margin * 2) / 2f).toInt().coerceAtLeast(1),
            ceil((size.height + margin * 2) / 2f).toInt().coerceAtLeast(1),
        )
        fun offscreen() = context.createGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
        fun tap(source: GraphicsLayer, x: Float, y: Float, alpha: Float) = context.createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.ModulateAlpha
            translationX = x
            translationY = y
            this.alpha = alpha
            record(source.size) { drawLayer(source) }
            taps += this
        }

        val capture = offscreen().also { capture = it }
        capture.record(captureSize, recordCapture)
        // Halvings: each level draws the one above once at half size, so the walks do not multiply.
        var source = capture
        for (level in 2..plan.levels) {
            val from = source
            val down = IntSize(ceil(from.size.width / 2f).toInt().coerceAtLeast(1), ceil(from.size.height / 2f).toInt().coerceAtLeast(1))
            source = offscreen().apply {
                record(down) { scale(HALF, HALF, pivot = Offset.Zero) { drawLayer(from) } }
            }
            levels += source
        }
        // The Gaussian, across and then down, on whole pixels.
        val smallest = source
        val across = List(plan.taps.size) { i -> tap(smallest, plan.taps[i], 0f, plan.alphas[i]) }
        val horizontal = offscreen().apply { record(smallest.size) { across.forEach { drawLayer(it) } } }
        val down = List(plan.taps.size) { i -> tap(horizontal, 0f, plan.taps[i], plan.alphas[i]) }
        vertical = offscreen().apply { record(smallest.size) { down.forEach { drawLayer(it) } } }
        this@LegacyGlassNode.horizontal = horizontal
        glass = context.createGraphicsLayer()
        builtRadius = radiusPx
        builtSize = size
        builtSpec = null
    }

    private fun ContentDrawScope.recordGlass(glass: GraphicsLayer) {
        val spec = spec
        val blurred = vertical ?: return
        val factor = (plan ?: return).scale.toFloat()
        val margin = margin
        glass.compositingStrategy = if (spec.mask != null) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        glass.alpha = spec.alpha
        glass.clip = true
        glass.record {
            translate(-margin, -margin) {
                scale(factor, factor, pivot = Offset.Zero) { drawLayer(blurred) }
            }
            if (spec.tint.alpha > 0f) drawRect(spec.tint)
            spec.mask?.let { drawRect(it, blendMode = BlendMode.DstIn) }
        }
        builtSpec = spec
    }

    private fun releaseLayers() {
        val context = graphicsContext
        if (context != null) {
            capture?.let(context::releaseGraphicsLayer)
            levels.forEach(context::releaseGraphicsLayer)
            taps.forEach(context::releaseGraphicsLayer)
            horizontal?.let(context::releaseGraphicsLayer)
            vertical?.let(context::releaseGraphicsLayer)
            glass?.let(context::releaseGraphicsLayer)
        }
        capture = null
        levels.clear()
        taps.clear()
        horizontal = null
        vertical = null
        glass = null
        plan = null
        builtRadius = -1f
        builtSize = Size.Unspecified
        builtSpec = null
    }
}

/**
 * Haze's traversal key for its sources; the node class is public, the key behind it is not (Haze
 * 1.7.3). Recheck the self-draw guard above when Haze is updated.
 */
private val SourceTraverseKey: Any = HazeSourceNode(HazeState()).traverseKey

private const val HALF = 0.5f
private const val EDGE_REACH = 2.5f

// Everything but the alpha, compared without a copy: draw() must not allocate.
private fun LegacyGlassElement.drawsLike(other: LegacyGlassElement) =
    state == other.state && background == other.background && tint == other.tint &&
        blurRadius == other.blurRadius && mask == other.mask
