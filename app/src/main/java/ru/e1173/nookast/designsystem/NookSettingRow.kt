package ru.e1173.nookast.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * One setting in a settings card: a title, an optional description under it and a [trailing]
 * control (a switch, a value). The geometry of the existing settings rows: 16 dp to the control,
 * the description 4 dp under the title. [onClick] makes the whole row a tap target.
 */
@Composable
fun NookSettingRow(
    title: String,
    description: String?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit,
) {
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth()) {
    val half = maxWidth / 2
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick).padding(vertical = NookSpacing.xs) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NookSpacing.l),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = NookType.barTitle)
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = NookSpacing.xs),
                )
            }
        }
        // The control takes at most half the row, so a long value never squeezes the title into
        // broken words in a narrow dialog (merge check, 14.11.2026).
        Box(Modifier.widthIn(max = half), contentAlignment = Alignment.CenterEnd) { trailing() }
    }
    }
}

/** The line between settings in one card, as the existing cards draw it. */
@Composable
fun NookRowDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier = modifier.padding(vertical = NookSpacing.s), color = MaterialTheme.colorScheme.outlineVariant)
}
