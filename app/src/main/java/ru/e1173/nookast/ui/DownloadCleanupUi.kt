package ru.e1173.nookast.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.NookButton
import ru.e1173.nookast.designsystem.NookButtonVariant
import ru.e1173.nookast.designsystem.NookChoice
import ru.e1173.nookast.designsystem.NookChoiceRow
import ru.e1173.nookast.designsystem.NookSpacing
import ru.e1173.nookast.offline.DELETE_AFTER_DAY_CHOICES

/** «Never» or «N days». */
@Composable
internal fun daysLabel(days: Int): String =
    if (days <= 0) stringResource(R.string.device_cleanup_never) else pluralStringResource(R.plurals.device_cleanup_days, days, days)

/** One podcast's own choices; null follows Settings. Opened from the podcast's gear. */
@Composable
internal fun PodcastDownloadCleanupDialog(
    defaultDeletePlayed: Boolean,
    defaultDeleteAfterDays: Int,
    deletePlayed: Boolean?,
    deleteAfterDays: Int?,
    onChange: (deletePlayed: Boolean?, deleteAfterDays: Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    var played by remember { mutableStateOf(deletePlayed) }
    var days by remember { mutableStateOf(deleteAfterDays) }
    val onLabel = stringResource(R.string.device_cleanup_on)
    val offLabel = stringResource(R.string.device_cleanup_off)
    ru.e1173.nookast.designsystem.ScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.device_cleanup_podcast)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(NookSpacing.s)) {
                Text(stringResource(R.string.device_cleanup_podcast_help), style = MaterialTheme.typography.bodyMedium)
                val playedDefault = stringResource(R.string.device_cleanup_default_value, if (defaultDeletePlayed) onLabel else offLabel)
                NookChoiceRow(
                    title = stringResource(R.string.device_cleanup_delete_played),
                    choices = listOf(NookChoice(null, playedDefault), NookChoice(true, onLabel), NookChoice(false, offLabel)),
                    selected = played,
                    onChoose = { choice ->
                        played = choice
                        onChange(played, days)
                    },
                )
                val daysDefault = stringResource(R.string.device_cleanup_default_value, daysLabel(defaultDeleteAfterDays))
                NookChoiceRow(
                    title = stringResource(R.string.device_cleanup_delete_after),
                    choices = listOf(NookChoice<Int?>(null, daysDefault)) + DELETE_AFTER_DAY_CHOICES.map { NookChoice(it, daysLabel(it)) },
                    selected = days,
                    shown = days?.let { daysLabel(it) } ?: daysDefault,
                    onChoose = { choice ->
                        days = choice
                        onChange(played, days)
                    },
                )
            }
        },
        confirmButton = {
            NookButton(text = stringResource(R.string.device_cleanup_done), onClick = onDismiss, variant = NookButtonVariant.Text)
        },
    )
}
