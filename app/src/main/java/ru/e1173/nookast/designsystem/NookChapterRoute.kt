package ru.e1173.nookast.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

enum class RoutePart { BEHIND, CURRENT, AHEAD }

/**
 * One row's piece of the way down the chapters (DEC-102), at [x] from the row's start: a straight line with a
 * station for every chapter. Passed stations are full, the ones ahead are open and quiet, the current one is a
 * ring with a point in it. The current station stands at [stationY], level with the first line of the title,
 * the others in the middle of their rows. [more]: the list is a window, and the way comes from above its first
 * row and goes on below its last one.
 */
@Composable
fun Modifier.chapterRoute(part: RoutePart, x: Dp, stationY: Dp, scale: Float, first: Boolean, last: Boolean, more: Boolean): Modifier {
    val colors = LocalNookastColors.current
    val passed = if (LocalThemePalette.current == ThemePalette.SIGNATURE) colors.stripStart else colors.trackFill
    return drawWithCache {
        val unit = 1.dp.toPx() * scale
        val cx = if (layoutDirection == LayoutDirection.Rtl) size.width - x.toPx() else x.toPx()
        val at = Offset(cx, if (part == RoutePart.CURRENT) stationY.toPx() else size.height / 2f)
        val radius = if (part == RoutePart.CURRENT) RING * unit else STATION * unit
        val line = LINE * unit
        val above = if (part == RoutePart.AHEAD) colors.timelineTrack else passed
        val below = if (part == RoutePart.BEHIND) passed else colors.timelineTrack
        // Over the hairline, which takes whole pixels, to the next row; the current one has none under it.
        val end = size.height + if (part == RoutePart.CURRENT || last) 0f else ceil(1.dp.toPx())
        val comes = if (first) Brush.verticalGradient(listOf(above.copy(alpha = 0f), above), 0f, at.y - radius) else SolidColor(above)
        val goes = if (last) Brush.verticalGradient(listOf(below, below.copy(alpha = 0f)), at.y + radius, size.height) else SolidColor(below)
        // A soft shadow of light that starts under the ring and leaves its inside clear.
        val reach = (RING + GLOW) * unit
        val edge = RING / (RING + GLOW)
        val light = colors.accent.copy(alpha = if (colors.isDark) GLOW_NIGHT else GLOW_DAY)
        val glow = Brush.radialGradient(
            edge to Color.Transparent, edge to light, (1f + edge) / 2f to light.copy(alpha = light.alpha * 0.3f), 1f to Color.Transparent,
            center = at, radius = reach,
        )
        onDrawBehind {
            if (!first || more) drawLine(comes, Offset(cx, 0f), Offset(cx, at.y - radius), line)
            if (!last || more) drawLine(goes, Offset(cx, at.y + radius), Offset(cx, end), line)
            when (part) {
                RoutePart.BEHIND -> drawCircle(passed, radius, at)
                RoutePart.AHEAD -> drawCircle(colors.timelineTrack, radius - line / 2f, at, style = Stroke(line))
                RoutePart.CURRENT -> {
                    drawCircle(glow, reach, at)
                    drawCircle(colors.accent, radius - line / 2f, at, style = Stroke(line))
                    drawCircle(colors.accent, POINT * unit, at)
                }
            }
        }
    }
}

private const val LINE = 2.2f
private const val STATION = 4f
private const val RING = 7.5f
private const val POINT = 3f
private const val GLOW = 7f

// Half of the alphas of the approved mock (0.75 and 0.4): a blurred shadow has half its strength at the edge.
private const val GLOW_NIGHT = 0.38f
private const val GLOW_DAY = 0.2f
