package ru.e1173.nookast.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp

/**
 * Two pages under one glass capsule (DEC-098). The lens stands where [position] says, 0 on the first page and
 * 1 on the second, so it goes with the finger that turns the pages; midway it stretches like a drop, and a
 * label takes the accent exactly where the lens covers it. The touch area is 48 dp high at least.
 */
@Composable
fun NookLensSwitch(
    labels: Pair<String, String>,
    position: () -> Float,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 36.dp,
    textSize: Float = 13f,
    /** The first page's part of the width: its word may be the shorter one. */
    split: Float = 0.5f,
) {
    val colors = LocalNookastColors.current
    val haptics = rememberNookHaptics()
    val names = listOf(labels.first, labels.second)
    val shares = listOf(split, 1f - split)
    // The frame's smoked glass: the ground shows through and goes darker, not greyer.
    val glass = if (colors.isDark) colors.surface.copy(alpha = 0.58f) else colors.surface
    val rim = if (colors.isDark) Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f))) else SolidColor(colors.cardOutline)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.height(maxOf(48.dp, height)), contentAlignment = Alignment.Center) {
        // Both words keep one size: the longer one decides it for the shorter.
        val fits = with(LocalDensity.current) {
            names.zip(shares).minOf { (name, share) ->
                val width = measurer.measure(name, NookType.rowTitle.copy(fontWeight = FontWeight.Bold, fontSize = textSize.sp), maxLines = 1).size.width
                (maxWidth.toPx() * share - 2 * WORD_SIDE.toPx()) / width
            }
        }
        val wordSize = (textSize * fits.coerceAtMost(1f)).coerceAtLeast(MIN_WORD)
        Box(
            Modifier
                .fillMaxWidth()
                .height(height)
                .background(glass, NookShapes.full)
                .border(1.dp, rim, NookShapes.full)
                .drawBehind {
                    val lens = lensRect(size, position(), split).mirrored(size.width, layoutDirection)
                    val radius = CornerRadius(lens.height / 2f)
                    if (colors.isDark) {
                        inset(lens.left, lens.top, size.width - lens.right, size.height - lens.bottom) {
                            drawCssShadow(colors.accent.copy(alpha = 0.20f), 14.dp, lens.height / 2f)
                        }
                        drawRoundRect(colors.stripStart.copy(alpha = 0.20f), lens.topLeft, lens.size, radius)
                        // Light along the top edge alone, as on a drop of glass.
                        val edge = Brush.verticalGradient(0f to Color.White.copy(alpha = 0.18f), 0.4f to Color.Transparent, startY = lens.top, endY = lens.bottom)
                        drawRoundRect(edge, lens.topLeft, lens.size, radius, style = Stroke(1.dp.toPx()))
                    } else {
                        drawRoundRect(colors.tintContainer, lens.topLeft, lens.size, radius)
                        drawRoundRect(colors.stripStart.copy(alpha = 0.34f), lens.topLeft, lens.size, radius, style = Stroke(1.dp.toPx()))
                    }
                },
        ) {
            // What the lens covers is drawn once, by the layer above.
            LensLabels(
                names,
                shares,
                colors.textSecondary,
                wordSize,
                FontWeight.SemiBold,
                Modifier.drawWithContent { clipPath(lensPath(lensRect(size, position(), split).mirrored(size.width, layoutDirection)), ClipOp.Difference) { this@drawWithContent.drawContent() } },
            )
            LensLabels(
                names,
                shares,
                colors.accentText,
                wordSize,
                FontWeight.Bold,
                Modifier.drawWithContent { clipPath(lensPath(lensRect(size, position(), split).mirrored(size.width, layoutDirection))) { this@drawWithContent.drawContent() } },
            )
        }
        Row(Modifier.fillMaxWidth().fillMaxHeight().selectableGroup()) {
            names.forEachIndexed { index, name ->
                Box(
                    Modifier
                        .weight(shares[index])
                        .fillMaxHeight()
                        .focusRing(NookShapes.full)
                        .selectable(index == selectedIndex, remember { MutableInteractionSource() }, indication = null, role = Role.Tab) {
                            if (index != selectedIndex) haptics.tick()
                            onSelect(index)
                        },
                    contentAlignment = Alignment.Center,
                ) { LensLabel(name, Color.Transparent, wordSize, FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun LensLabels(names: List<String>, shares: List<Float>, color: Color, textSize: Float, weight: FontWeight, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().fillMaxHeight().clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
        names.forEachIndexed { index, name ->
            Box(Modifier.weight(shares[index]), contentAlignment = Alignment.Center) { LensLabel(name, color, textSize, weight) }
        }
    }
}

@Composable
private fun LensLabel(name: String, color: Color, textSize: Float, weight: FontWeight) {
    Text(
        name,
        Modifier.padding(horizontal = WORD_SIDE),
        style = NookType.rowTitle.copy(fontWeight = weight),
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        // A long word or a large system type shrinks to its half instead of being cut (BL-036).
        autoSize = TextAutoSize.StepBased(minFontSize = MIN_WORD.sp, maxFontSize = textSize.sp, stepSize = 0.25.sp),
    )
}

/** [at] seen from the other side where the row runs from right to left. */
internal fun Rect.mirrored(width: Float, direction: LayoutDirection): Rect =
    if (direction == LayoutDirection.Rtl) Rect(width - right, top, width - left, bottom) else this

/** Where the lens is: a hair inside the capsule, longest midway between the pages. */
internal fun lensRect(size: Size, position: Float, split: Float): Rect {
    val p = position.coerceIn(0f, 1f)
    val inset = size.height / LENS_INSET_PART
    val stretch = 4f * p * (1f - p) * size.width * LENS_STRETCH
    val left = lerp(inset, size.width * split, p) - stretch / 2f
    val right = lerp(size.width * split, size.width - inset, p) + stretch / 2f
    // What the drop gains in length it loses in height.
    val thin = 4f * p * (1f - p) * size.height * LENS_THIN
    return Rect(left.coerceAtLeast(inset), inset + thin, right.coerceAtMost(size.width - inset), size.height - inset - thin)
}

private val WORD_SIDE = 8.dp
private const val MIN_WORD = 9f
private const val LENS_INSET_PART = 12f
private const val LENS_STRETCH = 0.12f
private const val LENS_THIN = 0.05f
