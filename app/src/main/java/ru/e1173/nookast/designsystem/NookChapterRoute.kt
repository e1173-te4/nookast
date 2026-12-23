package ru.e1173.nookast.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

enum class RoutePart { BEHIND, CURRENT, AHEAD }

/**
 * One row's piece of the way down the chapters (DEC-098), at [x] from the row's start. The passed line waves a
 * whole number of times per row, so the pieces join whatever the row's height: two strands in Signature, one in
 * the other themes. The ball stands level with the first line of the current chapter.
 */
@Composable
fun Modifier.chapterRoute(part: RoutePart, x: Dp, ballY: Dp, scale: Float, first: Boolean, last: Boolean): Modifier {
    val colors = LocalNookastColors.current
    val plaited = LocalThemePalette.current == ThemePalette.SIGNATURE
    return drawWithCache {
        val unit = 1.dp.toPx() * scale
        val cx = if (layoutDirection == LayoutDirection.Rtl) size.width - x.toPx() else x.toPx()
        val ball = ballY.toPx()
        val passedTo = when (part) {
            // Over the hairline to the next row.
            RoutePart.BEHIND -> size.height + 1.dp.toPx()
            RoutePart.CURRENT -> ball
            RoutePart.AHEAD -> 0f
        }
        val top = 0f
        val strands = if (passedTo <= top || (first && part == RoutePart.CURRENT)) {
            emptyList()
        } else {
            val waves = ((passedTo - top) / (WAVE * unit)).roundToInt().coerceAtLeast(1)
            (if (plaited) listOf(1f to colors.stripStart, -1f to colors.stripEnd) else listOf(1f to colors.trackFill)).map { (side, color) ->
                strand(cx, top, passedTo, side * 3.5f * unit, waves, unit) to color
            }
        }
        val stroke = Stroke(2.2f * unit, cap = StrokeCap.Round)
        val gap = 3f * unit
        val aheadFrom = if (part == RoutePart.CURRENT) ball + 11f * unit else gap
        val glow = Brush.radialGradient(listOf(colors.accent.copy(alpha = 0.55f), Color.Transparent), Offset(cx, ball), 18f * unit)
        val body = Brush.radialGradient(listOf(colors.stripStart, colors.stripEnd), Offset(cx - 2f * unit, ball - 3f * unit), 12f * unit)
        onDrawBehind {
            if (part != RoutePart.BEHIND) {
                val to = size.height - if (last) 6f * unit else gap
                if (to > aheadFrom) drawLine(colors.timelineTrack, Offset(cx, aheadFrom), Offset(cx, to), 2.6f * unit, StrokeCap.Round)
            }
            strands.forEach { (path, color) ->
                // The way comes out of the chapters above the short list.
                val ink = if (first) Brush.verticalGradient(listOf(color.copy(alpha = 0f), color), 0f, 22f * unit) else SolidColor(color)
                drawPath(path, ink, style = stroke)
            }
            if (part == RoutePart.CURRENT) {
                if (colors.isDark) drawRect(glow, Offset(cx - 18f * unit, ball - 18f * unit), Size(36f * unit, 36f * unit))
                drawCircle(body, 8f * unit, Offset(cx, ball))
            }
        }
    }
}

private fun strand(cx: Float, from: Float, to: Float, amplitude: Float, waves: Int, step: Float): Path = Path().apply {
    var y = from
    moveTo(cx, y)
    while (y < to) {
        y = (y + step).coerceAtMost(to)
        lineTo(cx + amplitude * sin(2f * PI.toFloat() * waves * (y - from) / (to - from)), y)
    }
}

private const val WAVE = 46f
