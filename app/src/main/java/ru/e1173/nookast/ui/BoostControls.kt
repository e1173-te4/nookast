package ru.e1173.nookast.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.DockBoost
import ru.e1173.nookast.player.SoundParameters
import ru.e1173.nookast.player.SoundSettingsModel

/** The playing podcast's boost for the player's dock (DEC-083). */
@Composable
internal fun dockBoost(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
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

        unavailable = if (ui.session.supported) null else stringResource(R.string.sound_unavailable),
    )
}

@Composable
internal fun boostValue(db: Int): String = if (db == 0) stringResource(R.string.sound_off) else stringResource(R.string.sound_plus_decibels, db)
