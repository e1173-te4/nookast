package ru.e1173.nookast.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookSlider
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.floatingShadow
import ru.e1173.nookast.designsystem.nookCard
import ru.e1173.nookast.player.SoundParameters
import ru.e1173.nookast.player.SoundSettingsModel

/**
 * The sound popover on a long press of Play (audio rework З13, DEC-060), built only from the design
 * system. Since DEC-075 it holds one control: the playing podcast's volume boost, with the limiter
 * line under it while the limiter is working hard.
 */
@Composable
internal fun SoundPopover(
    largeControls: Boolean,
    maxWidth: Dp,
    maxHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val model: SoundSettingsModel = viewModel()
    val ui by model.ui.collectAsStateWithLifecycle()
    val colors = LocalNookastColors.current
    val scale = if (largeControls) 4f / 3f else 1f
    val radius = if (largeControls) NookShapes.xlRadius else NookShapes.lRadius
    Column(
        modifier
            .width(minOf(320.dp * scale, maxWidth))
            .heightIn(max = maxHeight)
            .floatingShadow(radius)
            .nookCard(radius = radius)
            // Taps inside stay inside: the scrim behind closes the popover.
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp * scale, vertical = 18.dp * scale),
        verticalArrangement = Arrangement.spacedBy(14.dp * scale),
    ) {
        if (!ui.session.supported) {
            Text(stringResource(R.string.sound_unavailable), style = NookType.bodySmall.scaled(scale), color = colors.textSecondary)
        }
        SectionHeader(stringResource(R.string.sound_this_podcast), ui.session.podcastTitle, scale)
        VolumeSlider(stringResource(R.string.sound_volume), ui.podcast.volumeDb, scale, model::setVolume)
        if (ui.session.limiterHolding) {
            Text(stringResource(R.string.sound_limiter_holding), style = NookType.bodySmall.scaled(scale), color = colors.textSecondary)
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String?, scale: Float) {
    val colors = LocalNookastColors.current
    Column {
        Text(title, style = NookType.label.scaled(scale), color = colors.textSecondary, maxLines = 1)
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, style = NookType.rowTitle.scaled(scale), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun VolumeSlider(label: String, valueDb: Int, scale: Float, onChange: (Int) -> Unit) {
    val colors = LocalNookastColors.current
    val max = SoundParameters.MAX_VOLUME_DB
    val valueText = if (valueDb == 0) stringResource(R.string.sound_off) else stringResource(R.string.sound_plus_decibels, valueDb)
    // The thumb follows the finger; the stored value changes by whole decibels.
    var dragging by remember { mutableFloatStateOf(Float.NaN) }
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f), style = NookType.rowTitle.scaled(scale), color = colors.textPrimary)
            Text(valueText, style = NookType.bodySmall.scaled(scale), color = colors.textSecondary)
        }
        NookSlider(
            value = if (dragging.isNaN()) valueDb.toFloat() else dragging,
            onValueChange = { next ->
                dragging = next
                val whole = Math.round(next).coerceIn(0, max)
                if (whole != valueDb) onChange(whole)
            },
            valueRange = 0f..max.toFloat(),
            onValueChangeFinished = { dragging = Float.NaN },
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = label
                stateDescription = valueText
            },
        )
    }
}
