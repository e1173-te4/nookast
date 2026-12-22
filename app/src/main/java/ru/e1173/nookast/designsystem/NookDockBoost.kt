package ru.e1173.nookast.designsystem

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.designsystem.NookType.scaled

/** The podcast's volume boost in the player's dock: a button between the two others, and the slider it opens. */
@Immutable
class DockBoost(
    val valueDb: Int,
    val maxDb: Int,
    /** «Off» or «+6 dB». */
    val valueText: String,
    val label: String,
    val expanded: Boolean,
    val onExpandedChange: (Boolean) -> Unit,
    val onChange: (Int) -> Unit,
    /** What a press does, for TalkBack. */
    val openLabel: String,
    val closeLabel: String,
    val settingsLabel: String,
    /** Everything else the podcast has of its own. */
    val onSettings: (() -> Unit)?,
    /** Why the sound of this episode cannot be changed, instead of the slider. */
    val unavailable: String? = null,
)

/** Whole decibels; the thumb follows the finger between them. */
@Composable
fun NookBoostSlider(
    valueDb: Int,
    maxDb: Int,
    label: String,
    valueText: String,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var dragging by remember { mutableFloatStateOf(Float.NaN) }
    NookSlider(
        value = if (dragging.isNaN()) valueDb.toFloat() else dragging,
        onValueChange = { next ->
            dragging = next
            val whole = Math.round(next).coerceIn(0, maxDb)
            if (whole != valueDb) onChange(whole)
        },
        valueRange = 0f..maxDb.toFloat(),
        onValueChangeFinished = { dragging = Float.NaN },
        modifier = modifier.semantics {
            contentDescription = label
            stateDescription = valueText
        },
    )
}

/**
 * Whether the listener goes by focus: TalkBack, a keyboard, a knob. Only for them does the focus move
 * with the dock (BL-041); a finger already is where it pressed.
 */
@Composable
internal fun rememberFocusGuided(): () -> Boolean {
    val accessibility = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    val input = LocalInputModeManager.current
    return { accessibility?.isTouchExplorationEnabled == true || input.inputMode == InputMode.Keyboard }
}

/** The middle of the dock: the same disc as Download has; a boost that is on grows it into a capsule with its value. */
@Composable
internal fun DockBoostButton(boost: DockBoost, scale: Float, focus: FocusRequester) {
    val colors = LocalNookastColors.current
    val on = boost.valueDb > 0
    Box(
        Modifier
            // Large type makes the value wider than the button's usual room.
            .widthIn(min = BUTTON_WIDTH * scale)
            .heightIn(min = 36.dp * scale)
            .alpha(if (boost.unavailable == null) 1f else 0.4f)
            .clip(NookShapes.m)
            .focusRing(NookShapes.m)
            .focusRequester(focus)
            .focusProperties { canFocus = true }
            .clickable(onClickLabel = boost.openLabel, role = Role.Button) { boost.onExpandedChange(true) }
            .semantics {
                contentDescription = boost.label
                stateDescription = boost.unavailable ?: boost.valueText
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .heightIn(min = 24.dp * scale)
                .widthIn(min = 24.dp * scale)
                .background(colors.tintContainer, CircleShape)
                .padding(horizontal = if (on) 6.dp * scale else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp * scale, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The value has its own plus.
            Icon(if (on) NookIcons.Volume else NookIcons.VolumeBoost, null, Modifier.size(14.dp * scale), tint = colors.accentText)
            if (on) Text("+${boost.valueDb}", style = NookType.label.scaled(scale), color = colors.accentText, maxLines = 1, softWrap = false)
        }
    }
}

/** The dock while the boost is set: what it is, the slider, its value, and the way to the podcast's other settings. */
@Composable
internal fun DockBoostPanel(boost: DockBoost, scale: Float, modifier: Modifier = Modifier) {
    val colors = LocalNookastColors.current
    // The disc comes from the middle, where it was pressed, to the side, where it closes the panel.
    val travel = remember { Animatable(1f) }
    LaunchedEffect(Unit) { travel.animateTo(0f, NookMotion.spatial()) }
    val sliderFocus = remember { FocusRequester() }
    val guided = rememberFocusGuided()
    if (boost.unavailable == null) LaunchedEffect(Unit) { if (guided()) sliderFocus.requestFocus() }
    var width by remember { mutableIntStateOf(0) }
    Row(modifier.fillMaxWidth().heightIn(min = 36.dp * scale).onSizeChanged { width = it.width }, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .graphicsLayer { translationX = travel.value * (width - size.width) / 2f }
                .size(36.dp * scale)
                .clip(CircleShape)
                .clickable(onClickLabel = boost.closeLabel, role = Role.Button) { boost.onExpandedChange(false) }
                .semantics {
                    contentDescription = boost.label
                    stateDescription = boost.unavailable ?: boost.valueText
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(24.dp * scale).background(colors.tintContainer, CircleShape), contentAlignment = Alignment.Center) {
                Icon(NookIcons.VolumeBoost, null, Modifier.size(14.dp * scale), tint = colors.accentText)
            }
        }
        if (boost.unavailable != null) {
            Text(
                boost.unavailable,
                Modifier.weight(1f).padding(horizontal = 8.dp * scale),
                style = NookType.bodySmall.scaled(scale),
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            DockBoostSlider(
                boost,
                Modifier.focusRequester(sliderFocus).graphicsLayer { alpha = (1f - travel.value).coerceIn(0f, 1f) }.weight(1f).padding(start = 4.dp * scale).height(36.dp * scale),
            )
            Text(
                boost.valueText,
                // Wide enough for «+30 dB»: the slider does not move while the number grows.
                Modifier.widthIn(min = VALUE_WIDTH * scale).padding(start = 6.dp * scale),
                style = NookType.label.scaled(scale),
                color = if (boost.valueDb > 0) colors.accentText else colors.textSecondary,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
            )
        }
        if (boost.onSettings != null) {
            Box(Modifier.padding(start = 12.dp * scale, end = 4.dp * scale).width(1.dp).height(24.dp * scale).background(colors.divider))
            Box(
                Modifier
                    .size(36.dp * scale)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = boost.onSettings)
                    .semantics { contentDescription = boost.settingsLabel },
                contentAlignment = Alignment.Center,
            ) {
                Icon(NookIcons.Settings, null, Modifier.size(19.dp * scale), tint = colors.textPrimary)
            }
        }
    }
}

/**
 * The dock's slider moves by the drag alone: it opens under the finger that pressed the button, and a press
 * that jumped to its place would turn the sound up by twenty decibels.
 */
@Composable
private fun DockBoostSlider(boost: DockBoost, modifier: Modifier) {
    val haptics = rememberNookHaptics()
    val current by rememberUpdatedState(boost)
    var place by remember { mutableFloatStateOf(Float.NaN) }
    fun set(db: Float) {
        val whole = Math.round(db).coerceIn(0, current.maxDb)
        if (whole == current.valueDb) return
        haptics.tick()
        current.onChange(whole)
    }
    Box(
        modifier
            .semantics {
                contentDescription = boost.label
                stateDescription = boost.valueText
                // A step of the volume keys under TalkBack is a decibel.
                progressBarRangeInfo = ProgressBarRangeInfo(boost.valueDb.toFloat(), 0f..boost.maxDb.toFloat(), boost.maxDb - 1)
                setProgress { set(it); true }
            }
            .focusRing(NookShapes.m)
            .onKeyEvent { key ->
                val step = when (key.key) {
                    Key.DirectionLeft, Key.Minus -> -1
                    Key.DirectionRight, Key.Plus -> 1
                    else -> return@onKeyEvent false
                }
                if (key.type == KeyEventType.KeyDown) set(current.valueDb + step.toFloat())
                true
            }
            .focusable()
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { place = current.valueDb.toFloat() },
                    onDragEnd = { place = Float.NaN },
                    onDragCancel = { place = Float.NaN },
                ) { change, dx ->
                    change.consume()
                    val travel = (size.width - THUMB.toPx()).coerceAtLeast(1f)
                    place = (place + dx / travel * current.maxDb).coerceIn(0f, current.maxDb.toFloat())
                    set(place)
                }
            },
    ) {
        NookSlider(
            value = if (place.isNaN()) boost.valueDb.toFloat() else place,
            onValueChange = {},
            valueRange = 0f..boost.maxDb.toFloat(),
            modifier = Modifier.matchParentSize().clearAndSetSemantics {},
        )
        // Over the slider, so that it never sees the finger.
        Box(Modifier.matchParentSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } })
    }
}

private val THUMB = 14.dp
private val BUTTON_WIDTH = 56.dp
private val VALUE_WIDTH = 54.dp
