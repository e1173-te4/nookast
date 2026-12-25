package ru.e1173.nookast.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * The glass under the current chapter, lit softly from its mark at [lightX]. Much quieter than
 * [currentRowCard]: that light stands behind a cover, here nothing hides it (user, 24.12.2026).
 */
@Composable
internal fun Modifier.currentChapterCard(playing: Boolean, lightX: Dp, scale: Float): Modifier {
    val colors = LocalNookastColors.current
    val light by animateFloatAsState(if (playing) 1f else 0f, playLightSpec(), label = "chapterLight")
    return clip(NookShapes.scaled(RADIUS, scale)).drawWithCache {
        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - lightX.toPx() else lightX.toPx()
        val center = Offset(x, size.height * 0.4f)
        val glass = colors.stripStart.copy(alpha = 0.13f)
        val glow = Brush.radialGradient(
            listOf(colors.accent.copy(alpha = if (colors.isDark) 0.20f else 0.10f), colors.accent.copy(alpha = 0f)),
            center,
            105.dp.toPx() * scale,
        )
        val line = 1.dp.toPx()
        val rim = colors.accent.copy(alpha = if (colors.isDark) 0.22f else 0.14f)
        val corner = CornerRadius(RADIUS.toPx() * scale - line / 2f)
        onDrawBehind {
            drawRect(if (colors.isDark) glass else colors.tintContainer)
            drawRect(glow, alpha = 0.5f + 0.5f * light)
            drawRoundRect(rim, Offset(line / 2f, line / 2f), Size(size.width - line, size.height - line), corner, style = Stroke(line))
        }
    }
}

private val RADIUS = 14.dp
