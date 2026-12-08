@file:OptIn(dev.chrisbanes.haze.ExperimentalHazeApi::class)

package ru.e1173.nookast.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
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
import dev.chrisbanes.haze.HazeSourceNode
import dev.chrisbanes.haze.HazeState
import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.roundToInt

/**
 * Frosted glass for Android 11 and older, where there is no RenderEffect.
 *
 * Haze blurs there through RenderScript: it copies the content into a Surface, blurs it on a
 * background thread and shows the result one or more frames later, skipping new copies while one is
 * in flight. On a wide Android 11 screen the blur under the mini-player trailed the scrolling list,
 * and the status bar band flickered between blurred and sharp (user, 7.12.2026).
 *
 * This glass draws the same Haze source layers, but blurs them on the GPU within the frame: the
 * content is halved step by step through offscreen layers, each drawn into the next with bilinear
 * filtering, and scaled back up the same way. No pixel leaves the GPU, so the blur moves with the
 * content. The grid is fixed to the glass, so scrolled text does not jump from cell to cell.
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
    private val down = ArrayList<GraphicsLayer>()
    private val up = ArrayList<GraphicsLayer>()
    private var glass: GraphicsLayer? = null

    fun update(next: LegacyGlassElement) {
        if (next == spec) return
        spec = next
        invalidateDraw()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val position = coordinates.positionOnScreen()
        if (position != positionOnScreen) {
            positionOnScreen = position
            invalidateDraw()
        }
    }

    // The context that made the layers; onDetach may not read composition locals.
    private var graphicsContext: GraphicsContext? = null

    override fun onDetach() {
        val context = graphicsContext ?: return
        (down + up + listOfNotNull(glass)).forEach(context::releaseGraphicsLayer)
        down.clear()
        up.clear()
        glass = null
        positionOnScreen = Offset.Unspecified
    }

    override fun ContentDrawScope.draw() {
        val origin = positionOnScreen
        if (origin.isUnspecified || size.minDimension < 1f || spec.alpha <= 0f) {
            drawContent()
            return
        }
        val radiusPx = with(currentValueOf(LocalDensity)) { spec.blurRadius.toPx() }
        // A glass inside a source of its own state must not draw that source (or anything above
        // it), as Haze's own effect does not: it would draw itself.
        var ceiling = Float.POSITIVE_INFINITY
        traverseAncestors(SourceTraverseKey) { node ->
            val source = node as? HazeSourceNode
            if (source != null && source.state == spec.state) {
                ceiling = source.zIndex
                false
            } else {
                true
            }
        }
        val areas = spec.state.areas
            .filter { it.zIndex < ceiling && it.contentLayer?.isReleased == false && it.positionOnScreen.isSpecified }
            .sortedBy { it.zIndex }

        // Each halving roughly doubles the blur; the margin lets the edge rows blur in what lies
        // just outside the glass instead of a hard border.
        val steps = log2(radiusPx / RADIUS_PER_LEVEL).roundToInt().coerceIn(1, MAX_LEVELS)
        val margin = ceil(radiusPx)
        val captureWidth = size.width + margin * 2
        val captureHeight = size.height + margin * 2
        val context = currentValueOf(LocalGraphicsContext).also { graphicsContext = it }
        fun layer(list: ArrayList<GraphicsLayer>, index: Int): GraphicsLayer {
            while (list.size <= index) {
                list += context.createGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
            }
            return list[index]
        }
        fun levelSize(level: Int): IntSize {
            val factor = (1 shl level).toFloat()
            return IntSize(ceil(captureWidth / factor).toInt().coerceAtLeast(1), ceil(captureHeight / factor).toInt().coerceAtLeast(1))
        }

        // Down: the sources at half size, then each level halved again.
        val first = layer(down, 0)
        first.record(levelSize(1)) {
            if (spec.background.isSpecified) drawRect(spec.background)
            scale(HALF, HALF, pivot = Offset.Zero) {
                for (area in areas) {
                    val content = area.contentLayer ?: continue
                    val at = area.positionOnScreen - origin + Offset(margin, margin)
                    translate(at.x, at.y) { drawLayer(content) }
                }
            }
        }
        for (level in 2..steps) {
            val source = layer(down, level - 2)
            layer(down, level - 1).record(levelSize(level)) {
                scale(HALF, HALF, pivot = Offset.Zero) { drawLayer(source) }
            }
        }
        // Up: each level doubled into the one above, which smooths the coarse cells.
        var blurred = layer(down, steps - 1)
        for (level in steps - 1 downTo 1) {
            val source = blurred
            blurred = layer(up, level - 1).apply {
                record(levelSize(level)) {
                    scale(2f, 2f, pivot = Offset.Zero) { drawLayer(source) }
                }
            }
        }

        val out = glass ?: context.createGraphicsLayer().also { glass = it }
        out.compositingStrategy = if (spec.mask != null) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        out.alpha = spec.alpha
        out.clip = true
        val result = blurred
        out.record {
            translate(-margin, -margin) {
                scale(2f, 2f, pivot = Offset.Zero) { drawLayer(result) }
            }
            if (spec.tint.alpha > 0f) drawRect(spec.tint)
            spec.mask?.let { drawRect(it, blendMode = BlendMode.DstIn) }
        }
        drawLayer(out)
        drawContent()
    }
}

/**
 * Haze's traversal key for its sources; the node class is public, the key behind it is not (Haze
 * 1.7.3). Recheck the self-draw guard above when Haze is updated.
 */
private val SourceTraverseKey: Any = HazeSourceNode(HazeState()).traverseKey

private const val HALF = 0.5f

/** Blur radius, in px, that one halving stands for. */
private const val RADIUS_PER_LEVEL = 1.5f

private const val MAX_LEVELS = 5
