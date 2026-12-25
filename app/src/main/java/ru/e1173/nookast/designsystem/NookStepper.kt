package ru.e1173.nookast.designsystem

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.designsystem.NookType.scaled
import kotlinx.coroutines.delay

/**
 * «−», the value and «+» (DEC-105): two discs on the tint with the number between them, for a value that is found
 * by small steps. Holding a side repeats the step; [onStep] then gets `held = true` and may take a longer one.
 */

@Composable
fun NookStepper(
    value: String,
    onStep: (up: Boolean, held: Boolean) -> Unit,
    canDecrease: Boolean,
    canIncrease: Boolean,
    decreaseDescription: String,
    increaseDescription: String,
    modifier: Modifier = Modifier,
    valueDescription: String = value,
    scale: Float = 1f,
) {
    val colors = LocalNookastColors.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        StepperSide(NookIcons.Minus, decreaseDescription, valueDescription, canDecrease, scale) { held -> onStep(false, held) }
        Text(
            value,
            Modifier.padding(horizontal = 2.dp * scale).widthIn(min = 30.dp * scale),
            style = NookType.rowTitle.scaled(scale).copy(fontFeatureSettings = "tnum"),
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
        StepperSide(NookIcons.Plus, increaseDescription, valueDescription, canIncrease, scale) { held -> onStep(true, held) }
    }
}

@Composable
private fun StepperSide(
    icon: ImageVector,
    description: String,
    value: String,
    enabled: Boolean,
    scale: Float,
    onStep: (held: Boolean) -> Unit,
) {
    val colors = LocalNookastColors.current
    val haptics = rememberNookHaptics()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val step by rememberUpdatedState(onStep)
    // The release after a hold is not one more step.
    var held by remember { mutableStateOf(false) }
    // A hold may end without a click: at the limit, or with the finger off the button.
    LaunchedEffect(interaction) {
        interaction.interactions.collect { if (it is PressInteraction.Press) held = false }
    }
    LaunchedEffect(pressed, enabled) {
        if (!pressed || !enabled) return@LaunchedEffect
        delay(HOLD_MS)
        held = true
        while (true) {
            haptics.tick()
            step(true)
            delay(REPEAT_MS)
        }
    }
    Box(
        Modifier
            .size(48.dp * scale)
            .clip(CircleShape)
            .focusRing(NookShapes.full, colors.accent)
            .clickable(interaction, null, enabled = enabled, role = Role.Button) {
                if (!held) {
                    haptics.tick()
                    step(false)
                }
                held = false
            }
            .semantics {
                contentDescription = description
                stateDescription = value
            },
        contentAlignment = Alignment.Center,
    ) {
        // The disc is smaller than the place for the finger.
        Box(
            Modifier.size(36.dp * scale).clip(CircleShape).background(colors.tintContainer).indication(interaction, LocalIndication.current),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(16.dp * scale).alpha(if (enabled) 1f else DISABLED_GLYPH_ALPHA), tint = colors.accentText)
        }
    }
}

private const val HOLD_MS = 450L
private const val REPEAT_MS = 110L
private const val DISABLED_GLYPH_ALPHA = 0.35f
