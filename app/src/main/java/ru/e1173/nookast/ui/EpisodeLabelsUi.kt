package ru.e1173.nookast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.core.sync.EpisodeLabel
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookLabelColors
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled

/** The user's PinePods labels by episode (BL-081, DEC-094); empty on a server without them. */
internal val LocalEpisodeLabels = compositionLocalOf { emptyMap<Int, List<EpisodeLabel>>() }

/** More dots than this would be noise in a list; the card names them all. */
private const val LABEL_DOTS = 3

/**
 * The labels in a list row: small dots after the time, as Finder tags. The time and the download mark
 * come first: where little room is left, fewer dots are drawn. TalkBack reads all the names.
 */
@Composable
internal fun EpisodeLabelDots(labels: List<EpisodeLabel>, textScale: Float, modifier: Modifier = Modifier) {
    if (labels.isEmpty()) return
    val dark = LocalNookastColors.current.isDark
    val spoken = stringResource(R.string.episode_labels_spoken, labels.joinToString { it.name })
    Layout(
        content = {
            labels.take(LABEL_DOTS).forEach { label ->
                Box(Modifier.size(7.dp * textScale).background(NookLabelColors.of(label.color, dark), CircleShape))
            }
        },
        modifier = modifier.semantics { contentDescription = spoken },
    ) { dots, constraints ->
        // The gap is also the air before the first one, so a green dot is not taken for the download mark.
        val gap = (3.dp * textScale).roundToPx()
        val placed = dots.map { it.measure(Constraints()) }
        val step = gap + placed.first().width
        val shown = placed.take(constraints.maxWidth / step)
        layout(shown.size * step, placed.first().height) {
            shown.forEachIndexed { index, dot -> dot.placeRelative(gap + index * step, 0) }
        }
    }
}

/** The labels by name on the episode card: soft capsules that wrap, held to the end of the line. */
@Composable
internal fun EpisodeLabelCapsules(labels: List<EpisodeLabel>, scale: Float, modifier: Modifier = Modifier) {
    val colors = LocalNookastColors.current
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp * scale, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp * scale),
    ) {
        labels.forEach { label ->
            Text(
                label.name,
                style = NookType.label.scaled(scale),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .background(NookLabelColors.capsule(label.color, colors.isDark), NookShapes.full)
                    .padding(horizontal = 10.dp * scale, vertical = 4.dp * scale),
            )
        }
    }
}
