package ru.e1173.nookast.ui

import android.text.format.Formatter
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.NookActionRow
import ru.e1173.nookast.designsystem.NookButton
import ru.e1173.nookast.designsystem.NookButtonRow
import ru.e1173.nookast.designsystem.NookButtonVariant
import ru.e1173.nookast.designsystem.NookChoice
import ru.e1173.nookast.designsystem.NookChoiceRow
import ru.e1173.nookast.designsystem.NookRowFact
import ru.e1173.nookast.designsystem.NookSettingRow
import ru.e1173.nookast.designsystem.NookSettingsGroup
import ru.e1173.nookast.designsystem.NookSwitchRow
import ru.e1173.nookast.designsystem.ScaledAlertDialog
import ru.e1173.nookast.offline.DELETE_AFTER_DAY_CHOICES
import ru.e1173.nookast.offline.RemovableDownloads

/** What the listener changes in [DownloadsSettingsContent]. */
internal class DownloadsSettingsActions(
    val onDownloadPlaying: (Boolean) -> Unit = {},
    val onPrefetchOnMobile: (Boolean) -> Unit = {},
    val onDeletePlayed: (Boolean) -> Unit = {},
    val onDeleteAfterDays: (Int) -> Unit = {},
    val onAheadCache: (Int) -> Unit = {},
    val onClearCache: () -> Unit = {},
    val onAskDeleteAll: () -> Unit = {},
    val onDeleteAll: () -> Unit = {},
)

/** Settings → Downloads and storage (DEC-105): everything about the files on this device. */
@Composable
internal fun DownloadsSettings(queue: QueueUiState, onDownloadPlaying: (Boolean) -> Unit, onAheadCache: (Int) -> Unit, onClearCache: () -> Unit) {
    val player: PlayerSettingsViewModel = viewModel()
    val settings by player.settings.collectAsStateWithLifecycle()
    val queueModel: QueueViewModel = viewModel()
    // The open episode may have changed since the page was opened: the question counts anew.
    var asked by remember { mutableIntStateOf(0) }
    val removable by produceState(RemovableDownloads(0, 0L), queue.offlineDownloadBytes, queue.downloadStates, asked) { value = queueModel.removableDownloads() }
    DownloadsSettingsContent(
        settings = settings,
        downloadedBytes = queue.offlineDownloadBytes,
        temporaryBytes = queue.aheadCacheBytes,
        clearPending = queue.aheadCacheClearPending,
        removable = removable,
        actions = DownloadsSettingsActions(
            onDownloadPlaying = onDownloadPlaying,
            onPrefetchOnMobile = player::setPrefetchOnMobile,
            onDeletePlayed = player::setDeletePlayedDownloads,
            onDeleteAfterDays = player::setDeleteDownloadsAfterDays,
            onAheadCache = onAheadCache,
            onClearCache = onClearCache,
            onAskDeleteAll = { asked++ },
            onDeleteAll = queueModel::removeAllDownloads,
        ),
    )
}

@Composable
internal fun DownloadsSettingsContent(
    settings: PlayerSettings,
    downloadedBytes: Long,
    temporaryBytes: Long,
    clearPending: Boolean,
    removable: RemovableDownloads,
    actions: DownloadsSettingsActions,
) {
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    var asking by rememberSaveable { mutableStateOf(false) }
    NookSettingsGroup(label = stringResource(R.string.settings_storage_group)) {
        NookSettingRow(stringResource(R.string.settings_storage_downloads), null) { NookRowFact(size(downloadedBytes)) }
        NookButtonRow(
            title = stringResource(R.string.settings_storage_temporary),
            button = stringResource(R.string.clear_ahead_cache),
            onClick = actions.onClearCache,
            description = if (clearPending) stringResource(R.string.cache_clear_pending) else stringResource(R.string.settings_storage_temporary_help, size(temporaryBytes)),
            enabled = temporaryBytes > 0L && !clearPending,
        )
    }
    NookSettingsGroup(label = stringResource(R.string.settings_download_group)) {
        NookSwitchRow(
            stringResource(R.string.download_on_playback),
            settings.downloadWholeEpisodeOnPlayback,
            actions.onDownloadPlaying,
            description = stringResource(R.string.download_on_playback_help),
        )
        // Q-32: the quiet prefetch of an opened or next episode uses Wi-Fi only unless allowed here.
        NookSwitchRow(
            stringResource(R.string.prefetch_on_mobile),
            settings.prefetchOnMobile,
            actions.onPrefetchOnMobile,
            description = stringResource(R.string.prefetch_on_mobile_help),
        )
    }
    NookSettingsGroup(label = stringResource(R.string.settings_delete_group), footer = stringResource(R.string.device_cleanup_delete_after_help)) {
        NookSwitchRow(
            stringResource(R.string.device_cleanup_delete_played),
            settings.deletePlayedDownloads,
            actions.onDeletePlayed,
            description = stringResource(if (settings.deletePlayedDownloads) R.string.device_cleanup_delete_played_help else R.string.device_cleanup_keep_played_help),
        )
        NookChoiceRow(
            title = stringResource(R.string.device_cleanup_delete_after),
            choices = DELETE_AFTER_DAY_CHOICES.map { NookChoice(it, daysLabel(it)) },
            selected = settings.deleteDownloadsAfterDays,
            onChoose = actions.onDeleteAfterDays,
            description = stringResource(R.string.device_cleanup_delete_after_from),
            shown = daysLabel(settings.deleteDownloadsAfterDays),
        )
    }
    NookSettingsGroup {
        NookChoiceRow(
            title = stringResource(R.string.settings_ahead_cache_title),
            choices = AHEAD_CACHE_CHOICES.map { NookChoice(it, stringResource(R.string.settings_megabytes_value, it)) },
            selected = settings.aheadCacheMegabytes,
            onChoose = actions.onAheadCache,
            description = stringResource(R.string.settings_ahead_cache_description),
            // The former slider went by eights.
            shown = stringResource(R.string.settings_megabytes_value, settings.aheadCacheMegabytes),
        )
    }
    NookSettingsGroup {
        NookActionRow(stringResource(R.string.delete_all_downloads), {
            actions.onAskDeleteAll()
            asking = true
        }, destructive = true, enabled = removable.count > 0)
    }
    if (asking && removable.count > 0) DeleteAllDialog(removable, size(removable.bytes), { asking = false }, actions.onDeleteAll)
}

@Composable
private fun DeleteAllDialog(removable: RemovableDownloads, size: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val what = pluralStringResource(R.plurals.delete_all_downloads_text, removable.count, removable.count, size)
    ScaledAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_all_downloads_question)) },
        text = { Text(if (removable.keepsOpen) what + " " + stringResource(R.string.delete_all_downloads_keeps_open) else what) },
        dismissButton = { NookButton(stringResource(R.string.sync_cancel), onDismiss, variant = NookButtonVariant.Text) },
        confirmButton = {
            NookButton(
                onClick = {
                    onDismiss()
                    onDelete()
                },
                variant = NookButtonVariant.Text,
            ) { Text(stringResource(R.string.delete_all_downloads_confirm), color = MaterialTheme.colorScheme.error) }
        },
    )
}

private val AHEAD_CACHE_CHOICES = listOf(8, 16, 32, 64, 128)
