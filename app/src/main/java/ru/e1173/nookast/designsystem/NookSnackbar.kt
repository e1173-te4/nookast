package ru.e1173.nookast.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The app's one line about something just done, with a way back (BL-071): a floating capsule on the
 * surface above the mini player. Timing, TalkBack and the longer stay for people who need it come
 * from Material's host; a new line replaces the old one when its `showSnackbar` is cancelled.
 */
@Composable
fun NookSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data ->
        NookSnackbar(data.visuals.message, data.visuals.actionLabel, onAction = data::performAction)
    }
}

@Composable
fun NookSnackbar(message: String, actionLabel: String?, onAction: () -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalNookastColors.current
    Row(
        modifier
            .padding(horizontal = NookSpacing.l)
            .widthIn(max = 520.dp)
            .floatingShadow(NookShapes.xlRadius)
            .clip(NookShapes.xl)
            .background(colors.surface)
            .border(1.dp, colors.surfaceOutline, NookShapes.xl)
            // Takes the touches itself: one beside the action would open the row underneath.
            .pointerInput(Unit) {}
            .padding(start = NookSpacing.l, end = 6.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NookSpacing.s),
    ) {
        Text(
            message,
            style = NookType.body,
            color = colors.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).padding(vertical = 12.dp),
        )
        if (actionLabel != null) {
            NookButton(onClick = onAction, variant = NookButtonVariant.Text) {
                Text(actionLabel, style = NookType.rowTitle, color = colors.accentText)
            }
        }
    }
}
