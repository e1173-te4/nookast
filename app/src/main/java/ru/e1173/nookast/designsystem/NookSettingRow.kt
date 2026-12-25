package ru.e1173.nookast.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Taller rows and larger discs in the settings of a head unit (DEC-105). */
val LocalLargeRows = staticCompositionLocalOf { false }

private val controlScale: Float @Composable get() = if (LocalLargeRows.current) LARGE else 1f

/**
 * A group of settings (DEC-105): its [label] over a [nookCard], rows one under another with a thin line between
 * them, and an explanation of the whole group, the [footer], under the card. Rows bring their own insets; a row
 * that is not there leaves no line.
 */
@Composable
fun NookSettingsGroup(
    modifier: Modifier = Modifier,
    label: String? = null,
    footer: String? = null,
    dividerInset: Dp = NookSpacing.l,
    rows: @Composable () -> Unit,
) {
    val colors = LocalNookastColors.current
    Column(modifier.fillMaxWidth()) {
        if (label != null) {
            Text(
                label,
                Modifier.padding(start = NookSpacing.m, end = NookSpacing.m, bottom = NookSpacing.s).semantics { heading() },
                style = NookType.label,
                color = colors.textSecondary,
            )
        }
        NookRows(Modifier.fillMaxWidth().nookCard(), dividerInset, rows)
        if (footer != null) NookSettingsFooter(footer, Modifier.padding(top = NookSpacing.s))
    }
}

/** The quiet explanation under a group, or over one. */
@Composable
fun NookSettingsFooter(text: String, modifier: Modifier = Modifier, error: Boolean = false) {
    Text(
        text,
        modifier.padding(horizontal = NookSpacing.m),
        style = NookType.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else LocalNookastColors.current.textSecondary,
    )
}

/** Rows one under another, a line from [dividerInset] to the end between those that have a height. */
@Composable
fun NookRows(modifier: Modifier = Modifier, dividerInset: Dp = NookSpacing.l, rows: @Composable () -> Unit) {
    val line = LocalNookastColors.current.divider
    var tops by remember { mutableStateOf(emptyList<Int>()) }
    Layout(
        rows,
        modifier.drawBehind {
            val inset = dividerInset.toPx()
            tops.forEach { y ->
                val from = if (layoutDirection == LayoutDirection.Ltr) inset else 0f
                val to = if (layoutDirection == LayoutDirection.Ltr) size.width else size.width - inset
                drawLine(line, Offset(from, y.toFloat()), Offset(to, y.toFloat()), 1.dp.toPx())
            }
        },
    ) { measurables, constraints ->
        val placed = measurables.map { it.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)) }.filter { it.height > 0 }
        val starts = placed.runningFold(0) { sum, row -> sum + row.height }
        layout(constraints.maxWidth, starts.last().coerceIn(constraints.minHeight, constraints.maxHeight)) {
            placed.forEachIndexed { index, row -> row.placeRelative(0, starts[index]) }
            tops = starts.drop(1).dropLast(1)
        }
    }
}

/**
 * One setting (DEC-105): a title, an optional [description] under it and a [trailing] control. The control takes
 * the width it needs as long as no word of the title breaks. [onClick] makes the whole row a tap target.
 */
@Composable
fun NookSettingRow(
    title: String,
    description: String?,
    modifier: Modifier = Modifier,
    titleColor: Color = LocalNookastColors.current.textPrimary,
    descriptionColor: Color = LocalNookastColors.current.textSecondary,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    under: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val large = LocalLargeRows.current
    Layout(
        content = {
            Column {
                Text(title, style = NookType.rowTitle, color = titleColor)
                if (description != null) Text(description, Modifier.padding(top = 2.dp), style = NookType.bodySmall, color = descriptionColor)
                under?.invoke()
            }
            Box(contentAlignment = Alignment.CenterEnd) { trailing?.invoke() }
        },
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = if (large) 72.dp else 48.dp)
            .padding(start = 16.dp, end = if (large) 16.dp else 12.dp, top = if (large) 10.dp else 8.dp, bottom = if (large) 10.dp else 8.dp)
            .alpha(if (enabled) 1f else DISABLED),
    ) { (text, control), constraints ->
        val width = constraints.maxWidth
        val gap = NookSpacing.m.roundToPx()
        val free = (width - gap - text.minIntrinsicWidth(Constraints.Infinity)).coerceIn((width * LEAST_CONTROL).toInt(), width)
        val end = control.measure(Constraints(maxWidth = free))
        val words = text.measure(Constraints(maxWidth = if (end.width == 0) width else (width - gap - end.width).coerceAtLeast(0)))
        val height = maxOf(end.height, words.height, constraints.minHeight)
        layout(width, height) {
            words.placeRelative(0, (height - words.height) / 2)
            end.placeRelative(width - end.width, (height - end.height) / 2)
        }
    }
}

/** On or off; the whole row turns it over. [under] holds what the setting opens when it is on, as a clock. */
@Composable
fun NookSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    under: (@Composable () -> Unit)? = null,
) {
    NookSettingRow(
        title,
        description,
        modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        enabled = enabled,
        under = under,
    ) { NookSwitch(checked, onCheckedChange = null, enabled = enabled) }
}

/** One value of a [NookChoiceRow]. Choices between actions carry an [icon] each, values carry none (GUIDELINES). */
data class NookChoice<T>(val value: T, val label: String, val icon: ImageVector? = null, val dividerBefore: Boolean = false)

/**
 * A value chosen from a menu, in the accent with an arrow. [shown] says a value the menu does not have: what is
 * stored stays as it is until the user chooses.
 */
@Composable
fun <T> NookChoiceRow(
    title: String,
    choices: List<NookChoice<T>>,
    selected: T?,
    onChoose: (T) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    descriptionColor: Color = LocalNookastColors.current.textSecondary,
    shown: String? = null,
    enabled: Boolean = true,
) {
    var open by remember { mutableStateOf(false) }
    val current = choices.firstOrNull { it.value == selected }
    NookSettingRow(title, description, modifier, descriptionColor = descriptionColor, enabled = enabled, onClick = { open = true }) {
        Box {
            NookChoiceValue(shown ?: current?.label.orEmpty())
            NookChoiceMenu(open, { open = false }, choices, selected, onChoose)
        }
    }
}

/** The menu of a [NookChoiceRow], for a row that opens it from its own place. */
@Composable
fun <T> NookChoiceMenu(open: Boolean, onDismiss: () -> Unit, choices: List<NookChoice<T>>, selected: T?, onChoose: (T) -> Unit) {
    NookMenu(open, onDismiss) {
        choices.forEach { choice ->
            if (choice.dividerBefore) HorizontalDivider(Modifier.padding(vertical = NookSpacing.xs), thickness = 0.5.dp, color = LocalNookastColors.current.divider)
            NookMenuItem(
                choice.label,
                onClick = {
                    onDismiss()
                    onChoose(choice.value)
                },
                icon = choice.icon,
                checked = choice.value == selected,
            )
        }
    }
}

/** The value of a menu in the accent with an arrow; [small] under a title, as the hour of the sky. */
@Composable
fun NookChoiceValue(text: String, modifier: Modifier = Modifier, small: Boolean = false) {
    val colors = LocalNookastColors.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text,
            Modifier.weight(1f, fill = false),
            style = if (small) NookType.bodySmall else NookType.rowTitle,
            color = colors.accentText,
            textAlign = if (small) TextAlign.Start else TextAlign.End,
        )
        Icon(NookIcons.ChevronDown, null, Modifier.padding(start = if (small) 4.dp else 6.dp).size(if (small) 12.dp else 14.dp), tint = colors.accentText.copy(alpha = 0.6f))
    }
}

/** A row that opens a page or a card: a quiet [value] and an arrow. */
@Composable
fun NookNavRow(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, description: String? = null, value: String? = null, picture: (@Composable () -> Unit)? = null) {
    val colors = LocalNookastColors.current
    NookSettingRow(title, description, modifier, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (value != null) Text(value, Modifier.weight(1f, fill = false), style = NookType.body, color = colors.textSecondary, textAlign = TextAlign.End)
            picture?.invoke()
            Icon(NookIcons.ChevronRight, null, Modifier.padding(start = 6.dp).size(16.dp), tint = colors.textSecondary)
        }
    }
}

/** A quiet fact at the end of a row. */
@Composable
fun NookRowFact(text: String) {
    Text(text, style = NookType.body, color = LocalNookastColors.current.textSecondary, textAlign = TextAlign.End)
}

/** An action in words: in the accent, or in red when it deletes. */
@Composable
fun NookActionRow(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, destructive: Boolean = false, enabled: Boolean = true) {
    NookSettingRow(
        title,
        null,
        modifier,
        titleColor = if (destructive) MaterialTheme.colorScheme.error else LocalNookastColors.current.accentText,
        enabled = enabled,
        onClick = onClick,
    )
}

/** A row with a quiet button at its end. */
@Composable
fun NookButtonRow(
    title: String,
    button: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    descriptionColor: Color = LocalNookastColors.current.textSecondary,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    NookSettingRow(title, description, modifier, descriptionColor = descriptionColor) {
        NookButton(button, onClick, variant = NookButtonVariant.Tonal, enabled = enabled, loading = loading, scale = if (LocalLargeRows.current) LARGE_BUTTON else 1f, textScale = 1f)
    }
}

/** A number found by steps. [onStep] gets the direction and whether the button is held. */
@Composable
fun NookStepperRow(
    title: String,
    value: String,
    onStep: (up: Boolean, held: Boolean) -> Unit,
    canDecrease: Boolean,
    canIncrease: Boolean,
    decreaseDescription: String,
    increaseDescription: String,
    modifier: Modifier = Modifier,
    description: String? = null,
) {
    NookSettingRow(title, description, modifier) {
        NookStepper(value, onStep, canDecrease, canIncrease, decreaseDescription, increaseDescription, Modifier.discsOnInset(), scale = controlScale)
    }
}

/** The disc, not the finger's place around it, stands on the row's insets: the touch area runs over them. */
private fun Modifier.discsOnInset() = layout { measurable, constraints ->
    val over = 6.dp.roundToPx()
    val stepper = measurable.measure(constraints)
    layout(stepper.width - over, stepper.height - 2 * over) { stepper.placeRelative(0, -over) }
}

private const val LARGE = 1.25f
private const val LARGE_BUTTON = 1.2f
private const val LEAST_CONTROL = 0.4f
private const val DISABLED = 0.45f
