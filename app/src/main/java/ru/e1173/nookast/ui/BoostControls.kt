package ru.e1173.nookast.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.DockBoost
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookBoostSlider
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.player.SoundParameters
import ru.e1173.nookast.player.SoundSettingsModel

/** The playing podcast's boost for the player's dock (DEC-083). */
@Composable
internal fun dockBoost(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSettings: (() -> Unit)?,
): DockBoost {
    val model: SoundSettingsModel = viewModel()
    val ui by model.ui.collectAsStateWithLifecycle()
    val db = ui.podcast.volumeDb
    return DockBoost(
        valueDb = db,
        maxDb = SoundParameters.MAX_VOLUME_DB,
        valueText = boostValue(db),
        label = stringResource(R.string.sound_podcast_volume),
        expanded = expanded,
        onExpandedChange = onExpandedChange,
        onChange = model::setVolume,
        openLabel = stringResource(R.string.boost_open),
        closeLabel = stringResource(R.string.boost_close),
        settingsLabel = stringResource(R.string.podcast_settings),
        onSettings = onSettings,
        unavailable = if (ui.session.supported) null else stringResource(R.string.sound_unavailable),
    )
}

@Composable
private fun boostValue(db: Int): String = if (db == 0) stringResource(R.string.sound_off) else stringResource(R.string.sound_plus_decibels, db)

@Composable
internal fun LimiterLine(scale: Float) {
    Text(
        stringResource(R.string.sound_limiter_holding),
        Modifier.padding(bottom = 6.dp * scale),
        style = NookType.bodySmall.scaled(scale),
        color = LocalNookastColors.current.textSecondary,
    )
}

/** «Volume boost», its value and the slider in the podcast's card. */
@Composable
internal fun BoostSlider(valueDb: Int, scale: Float, onChange: (Int) -> Unit) {
    val colors = LocalNookastColors.current
    val label = stringResource(R.string.sound_volume)
    val valueText = boostValue(valueDb)
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp * scale)) {
            Text(label, Modifier.weight(1f), style = NookType.rowTitle.scaled(scale), color = colors.textPrimary)
            Text(valueText, style = NookType.rowTitle.scaled(scale), color = if (valueDb > 0) colors.accentText else colors.textSecondary)
        }
        NookBoostSlider(
            valueDb = valueDb,
            maxDb = SoundParameters.MAX_VOLUME_DB,
            label = label,
            valueText = valueText,
            onChange = onChange,
            modifier = Modifier
                // The track runs from edge to edge of the text above it: the slider keeps half a thumb at each end.
                .layout { measurable, constraints ->
                    val over = THUMB_HALF.roundToPx()
                    val width = constraints.maxWidth + 2 * over
                    val slider = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                    layout(constraints.maxWidth, slider.height) { slider.place(-over, 0) }
                }
                .height(40.dp * scale),
        )
    }
}

private val THUMB_HALF = 7.dp
