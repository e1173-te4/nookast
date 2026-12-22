package ru.e1173.nookast.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookFixedColors
import ru.e1173.nookast.designsystem.NookMotion

/** The device has no internet: the lists show what is saved and say so in their header (BL-029). */
internal val LocalOffline = compositionLocalOf { false }

/** The quiet «No internet» with the status dot of Home's header. */
@Composable
internal fun OfflineLabel(style: TextStyle, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(7.dp).background(NookFixedColors.alertCoral(false), CircleShape))
        Text(
            stringResource(R.string.src_pill_offline),
            style = style,
            color = LocalNookastColors.current.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The header's own quiet line ([content]), whose place [OfflineLabel] takes while there is no internet. The
 * line keeps its size underneath, so the header never jumps.
 */
@Composable
internal fun OfflineSlot(style: TextStyle, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val offline = LocalOffline.current
    val label by animateFloatAsState(if (offline) 1f else 0f, NookMotion.standard(), label = "offlineLabel")
    Box(modifier) {
        Box(
            Modifier
                .graphicsLayer { alpha = 1f - label }
                .then(if (offline) Modifier.clearAndSetSemantics { } else Modifier),
        ) { content() }
        if (offline || label > 0f) OfflineLabel(style, Modifier.graphicsLayer { alpha = label })
    }
}
