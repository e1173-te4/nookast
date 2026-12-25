package ru.e1173.nookast.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The app's menu (audit 3.6): a dropdown on the surface with radius m and a hairline outline,
 * scaled with the interface. Items are [NookMenuItem].
 */
@Composable
fun NookMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    minWidth: Dp = 220.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalNookastColors.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier.widthIn(min = minWidth),
        shape = NookShapes.m,
        // Some themes have a glassy surface, and the list read through the menu.
        containerColor = colors.surface.compositeOver(colors.background),
        border = BorderStroke(0.5.dp, colors.surfaceOutline),
    ) {
        InterfaceScaled { content() }
    }
}

/**
 * One menu item (audit 3.6): an optional [icon], and [destructive] items (delete a download,
 * unsubscribe, remove from the queue) in the error colour. A [checked] item is a switch: a check mark at
 * its end and the accent on its words while it is on.
 */
@Composable
fun NookMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    destructive: Boolean = false,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
    checked: Boolean? = null,
) {
    val colors = LocalNookastColors.current
    // Disabled items dim as Material's do (independent review of audit 3: they looked enabled).
    val base = if (destructive) MaterialTheme.colorScheme.error else colors.textPrimary
    val color = if (!enabled) base.copy(alpha = DISABLED_ITEM_ALPHA) else if (checked == true && !destructive) colors.accentText else base
    DropdownMenuItem(
        text = { Text(text, style = NookType.body, color = color) },
        onClick = onClick,
        modifier = if (checked == null) modifier else modifier.semantics { toggleableState = ToggleableState(checked) },
        enabled = enabled,
        leadingIcon = leading ?: icon?.let { { Icon(it, null, tint = if (destructive || !enabled) color else colors.accentText, modifier = Modifier.size(20.dp)) } },
        // Its place is held while it is off, or the menu would change its width with every tap.
        trailingIcon = checked?.let { on -> { Box(Modifier.size(20.dp)) { if (on) Icon(NookIcons.CheckLine, null, tint = colors.accentText) } } },
    )
}

private const val DISABLED_ITEM_ALPHA = 0.38f
