package ru.e1173.nookast.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.designsystem.NookType.scaled
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** A place of the bottom bar: its outline, its filled icon under the lens and its name. */
class NookBarItem(val icon: ImageVector, val chosenIcon: ImageVector, val label: String)

/** The bar's sizes: icon over label on a phone, side by side where there is room (DEC-098). */
enum class NookBarSize(val height: Dp, internal val lens: DpSize, internal val icon: Dp, internal val inline: Boolean, internal val textScale: Float) {
    PHONE(57.dp, DpSize(80.dp, 47.dp), 20.dp, false, 1f),
    WIDE(58.dp, DpSize(132.dp, 42.dp), 20.dp, true, 13f / 11f),
    CAR(64.dp, DpSize(168.dp, 46.dp), 24.dp, true, 16.5f / 11f),
}

/**
 * The bottom bar's places under one glass lens (DEC-098). The lens holds the icon with its label, flows to the
 * chosen place stretching like a drop, and goes with a finger drawn along the bar; whatever it covers takes the
 * accent and the filled icon. [selectedIndex] is −1 on a screen that belongs to none of them.
 */
@Composable
fun NookLensBar(items: List<NookBarItem>, selectedIndex: Int, onSelect: (Int) -> Unit, size: NookBarSize, modifier: Modifier = Modifier) {
    val colors = LocalNookastColors.current
    val haptics = rememberNookHaptics()
    val reduced = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    val place = remember { Animatable(selectedIndex.coerceAtLeast(0).toFloat()) }
    val drag = remember { mutableFloatStateOf(Float.NaN) }
    val chosen by rememberUpdatedState(selectedIndex)
    val select by rememberUpdatedState(onSelect)
    LaunchedEffect(selectedIndex) {
        if (selectedIndex < 0) return@LaunchedEffect
        if (reduced) place.snapTo(selectedIndex.toFloat()) else place.animateTo(selectedIndex.toFloat(), NookMotion.spatial())
    }

    val direction = LocalLayoutDirection.current

    fun lens(room: Size, unit: Float): Rect {
        val cell = room.width / items.size
        val stretch = (abs(place.velocity) * STRETCH).coerceAtMost(MAX_STRETCH) * unit
        val width = (size.lens.width.value * unit).coerceAtMost(cell - 2f * unit) + stretch
        val height = size.lens.height.value * unit - stretch * 0.1f
        val x = (cell * (place.value + 0.5f)).coerceIn(width / 2f + 2f * unit, room.width - width / 2f - 2f * unit)
        return Rect(x - width / 2f, (room.height - height) / 2f, x + width / 2f, (room.height + height) / 2f).mirrored(room.width, direction)
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(size.height)
            .pointerInput(items.size, reduced, direction) {
                val cell = this.size.width.toFloat() / items.size
                detectHorizontalDragGestures(
                    onDragStart = { drag.floatValue = place.value },
                    onDragEnd = {
                        val target = place.value.roundToInt().coerceIn(items.indices)
                        drag.floatValue = Float.NaN
                        // The lens settles even when the place is the one already shown.
                        scope.launch { if (reduced) place.snapTo(target.toFloat()) else place.animateTo(target.toFloat(), NookMotion.spatial()) }
                        if (target != chosen) select(target)
                    },
                    onDragCancel = {
                        drag.floatValue = Float.NaN
                        val home = chosen.coerceAtLeast(0).toFloat()
                        scope.launch { if (reduced) place.snapTo(home) else place.animateTo(home, NookMotion.spatial()) }
                    },
                ) { change, by ->
                    change.consume()
                    val before = drag.floatValue.roundToInt()
                    drag.floatValue = (drag.floatValue + (if (direction == LayoutDirection.Rtl) -by else by) / cell).coerceIn(0f, items.lastIndex.toFloat())
                    if (drag.floatValue.roundToInt() != before) haptics.tick()
                    val to = drag.floatValue
                    scope.launch { place.snapTo(to) }
                }
            }
            .drawBehind {
                if (chosen < 0 && drag.floatValue.isNaN()) return@drawBehind
                val at = lens(this.size, 1.dp.toPx())
                val radius = CornerRadius(at.height / 2f)
                if (colors.isDark) {
                    inset(at.left, at.top, this.size.width - at.right, this.size.height - at.bottom) {
                        drawCssShadow(colors.accent.copy(alpha = 0.22f), 14.dp, at.height / 2f)
                    }
                }
                drawRoundRect(if (colors.isDark) colors.stripStart.copy(alpha = 0.24f) else colors.tintContainer, at.topLeft, at.size, radius)
                drawRoundRect(colors.stripStart.copy(alpha = 0.32f), at.topLeft, at.size, radius, style = Stroke(1.dp.toPx()))
            },
    ) {
        // What the lens covers is drawn once, by the layer above.
        Row(
            Modifier.fillMaxSize().selectableGroup().drawWithContent {
                if (chosen < 0 && drag.floatValue.isNaN()) return@drawWithContent drawContent()
                clipPath(lensPath(lens(this.size, 1.dp.toPx())), ClipOp.Difference) { this@drawWithContent.drawContent() }
            },
        ) {
            items.forEachIndexed { index, item ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .focusRing(NookShapes.m)
                        .clip(NookShapes.m)
                        .selectable(index == selectedIndex, interactionSource = null, indication = null, role = Role.Tab) { onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) { BarPlace(item, item.icon, colors.textSecondary, size) }
            }
        }
        Row(
            Modifier.fillMaxSize().clearAndSetSemantics {}.drawWithContent {
                if (chosen < 0 && drag.floatValue.isNaN()) return@drawWithContent
                clipPath(lensPath(lens(this.size, 1.dp.toPx()))) { this@drawWithContent.drawContent() }
            },
        ) {
            items.forEach { item ->
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) { BarPlace(item, item.chosenIcon, colors.accentText, size) }
            }
        }
    }
}

internal fun lensPath(at: Rect): Path = Path().apply { addRoundRect(RoundRect(at, CornerRadius(at.height / 2f))) }

@Composable
private fun BarPlace(item: NookBarItem, icon: ImageVector, color: Color, size: NookBarSize) {
    val label = @Composable {
        Text(item.label, style = NookType.navLabel.scaled(size.textScale), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (size.inline) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(size.icon), tint = color)
            label()
        }
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Icon(icon, null, Modifier.size(size.icon), tint = color)
            label()
        }
    }
}

private const val STRETCH = 2.2f
private const val MAX_STRETCH = 26f
