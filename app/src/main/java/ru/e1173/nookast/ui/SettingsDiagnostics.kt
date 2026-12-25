package ru.e1173.nookast.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.e1173.nookast.BuildConfig
import ru.e1173.nookast.R
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.designsystem.LocalLargeRows
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookActionRow
import ru.e1173.nookast.designsystem.NookButton
import ru.e1173.nookast.designsystem.NookButtonRow
import ru.e1173.nookast.designsystem.NookButtonVariant
import ru.e1173.nookast.designsystem.NookEmptyState
import ru.e1173.nookast.designsystem.NookNavRow
import ru.e1173.nookast.designsystem.NookSettingRow
import ru.e1173.nookast.designsystem.NookSettingsFooter
import ru.e1173.nookast.designsystem.NookSettingsGroup
import ru.e1173.nookast.designsystem.NookSpacing
import ru.e1173.nookast.designsystem.NookSwitchRow
import ru.e1173.nookast.designsystem.NookTextField
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.ScaledAlertDialog
import ru.e1173.nookast.diagnostics.ControlJournal
import ru.e1173.nookast.diagnostics.ControlJournalSnapshot
import ru.e1173.nookast.diagnostics.DeviceDiagnostics
import ru.e1173.nookast.player.KnownHeadUnits
import ru.e1173.nookast.player.PlaybackUiState

/** What the listener does in [DiagnosticsSettingsContent]. */
internal class DiagnosticsSettingsActions(
    val onCheck: () -> Unit = {},
    val onRecord: (Boolean) -> Unit = {},
    val onMark: (String) -> Unit = {},
    val onOpenJournal: () -> Unit = {},
    val onOpenDevice: () -> Unit = {},
    val onShare: () -> Unit = {},
    val onCopy: () -> Unit = {},
    val onClear: () -> Unit = {},
    val onBroadcast: (Boolean) -> Unit = {},
    val onSignals: (Boolean) -> Unit = {},
)

/**
 * Settings → About → Diagnostics (user, 2.11.2026; DEC-105): the check of the connection, the debug log with its
 * marks, what can be done with it, and the switch for older players and displays. The log is [ControlJournal].
 */
@Composable
internal fun DiagnosticsSettings(playback: PlaybackUiState, onCheck: () -> Unit, onOpen: (SettingsSubpage) -> Unit) {
    val context = LocalContext.current
    val window = (LocalView.current.context as? Activity)?.window
    val journal = remember(context) { context.appGraph.controlJournal }
    val recording by journal.recording.collectAsStateWithLifecycle()
    val broadcast = remember(context) { context.appGraph.legacyMetadataBroadcast }
    val broadcasting by broadcast.enabled.collectAsStateWithLifecycle()
    val revision by journal.revision.collectAsStateWithLifecycle()
    val signals = remember(context) { context.appGraph.signalJournal }
    val allSignals by signals.recording.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    // In-app confirmation instead of a system toast, which ignores the car interface scale.
    var copiedMessage by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(copiedMessage) {
        if (copiedMessage != null) {
            delay(4_000)
            copiedMessage = null
        }
    }
    val sizeBytes by produceState(0L, revision) {
        // Records can arrive in bursts (a held key repeats); re-read at most a few times a second.
        delay(PREVIEW_DEBOUNCE_MS)
        value = withContext(Dispatchers.IO) { journal.sizeBytes() }
    }
    DiagnosticsSettingsContent(
        checking = playback.diagnosticsRunning,
        results = playback.diagnosticResults.map { result ->
            val host = result.requestedHost.ifBlank { result.resolvedHost }
            when {
                result.isAvailable -> stringResource(R.string.diagnostic_available, host, result.latencyMs)
                // Only the host has the episode's file; the other addresses are plain checks.
                playback.probes.origin.missing && result.fileMissing && host == playback.originHost -> stringResource(R.string.diagnostic_missing, host)
                else -> stringResource(R.string.diagnostic_unavailable, host)
            }
        },
        recording = recording,
        // Steering-wheel and head-unit markers belong to the car only (user, 6.11.2026).
        headUnit = remember(context) { KnownHeadUnits.current(context) != null },
        journalSize = Formatter.formatShortFileSize(context, sizeBytes),
        copied = copiedMessage?.let { stringResource(it) },
        broadcasting = broadcasting,
        allSignals = allSignals,
        actions = DiagnosticsSettingsActions(
            onCheck = onCheck,
            onRecord = { enabled ->
                val app = context.applicationContext
                journal.setRecording(enabled) { ControlJournalSnapshot.capture(app) }
            },
            onMark = journal::mark,
            onOpenJournal = { onOpen(SettingsSubpage.JOURNAL) },
            onOpenDevice = { onOpen(SettingsSubpage.DEVICE) },
            onShare = { scope.launch { shareJournal(context, journal, signals, window) } },
            onCopy = { scope.launch { copiedMessage = copyJournal(context, journal, window) } },
            onClear = {
                journal.clear()
                signals.clear()
            },
            onSignals = { signals.setRecording(it) },
            onBroadcast = broadcast::setEnabled,
        ),
    )
}

@Composable
internal fun DiagnosticsSettingsContent(
    checking: Boolean,
    results: List<String>,
    recording: Boolean,
    headUnit: Boolean,
    journalSize: String,
    copied: String?,
    broadcasting: Boolean,
    actions: DiagnosticsSettingsActions,
    allSignals: Boolean = false,
) {
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    NookSettingsGroup(label = stringResource(R.string.diagnostics_no_sound)) {
        NookButtonRow(
            title = stringResource(R.string.extended_diagnostics),
            button = stringResource(if (checking) R.string.diagnostics_running else R.string.settings_open),
            onClick = actions.onCheck,
            description = stringResource(R.string.settings_diagnostics_description),
            enabled = !checking,
        )
        if (results.isNotEmpty()) {
            Text(
                results.joinToString("\n"),
                Modifier.fillMaxWidth().padding(horizontal = NookSpacing.l, vertical = NookSpacing.m),
                style = NookType.bodySmall,
                color = LocalNookastColors.current.textSecondary,
            )
        }
    }
    NookSettingsGroup(label = stringResource(R.string.diagnostics_journal_group)) {
        NookSwitchRow(
            stringResource(R.string.control_journal_record),
            recording,
            actions.onRecord,
            description = stringResource(R.string.control_journal_record_help),
        )
        // «All signals» belongs to the car only (BL-102).
        if (headUnit) {
            NookSwitchRow(
                stringResource(R.string.control_journal_signals),
                allSignals,
                actions.onSignals,
                description = stringResource(R.string.control_journal_signals_description),
            )
        }
        JournalMark(recording, headUnit, actions.onMark)
    }
    NookSettingsGroup(footer = stringResource(R.string.control_journal_description)) {
        NookNavRow(stringResource(R.string.diagnostics_open_journal), actions.onOpenJournal, description = journalSize)
        NookNavRow(stringResource(R.string.diagnostics_device_group), actions.onOpenDevice, description = stringResource(R.string.diagnostics_device_row_help))
        NookActionRow(stringResource(R.string.control_journal_share), actions.onShare)
        NookSettingRow(
            stringResource(R.string.control_journal_copy),
            copied,
            titleColor = LocalNookastColors.current.accentText,
            onClick = actions.onCopy,
        )
        NookActionRow(stringResource(R.string.control_journal_clear), { confirmClear = true }, destructive = true)
    }
    NookSettingsGroup(label = stringResource(R.string.diagnostics_old_players)) {
        NookSwitchRow(
            stringResource(R.string.control_journal_broadcast),
            broadcasting,
            actions.onBroadcast,
            description = stringResource(R.string.control_journal_broadcast_description),
        )
    }
    if (confirmClear) {
        ScaledAlertDialog(
            onDismissRequest = { confirmClear = false },
            // The platform width is in system dp: in the car it squeezed the scaled dialog.
            properties = DialogProperties(usePlatformDefaultWidth = false),
            text = { Text(stringResource(R.string.control_journal_clear_confirm)) },
            confirmButton = {
                NookButton(
                    onClick = {
                        confirmClear = false
                        actions.onClear()
                    },
                    variant = NookButtonVariant.Text,
                ) { Text(stringResource(R.string.control_journal_clear), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { NookButton(stringResource(R.string.control_journal_cancel), { confirmClear = false }, variant = NookButtonVariant.Text) },
        )
    }
}

/** «What will you press now?»: one's own words, and in the car the quick marks the user liked, one tap each. */
@Composable
private fun JournalMark(recording: Boolean, headUnit: Boolean, onMark: (String) -> Unit) {
    val colors = LocalNookastColors.current
    val scale = if (LocalLargeRows.current) LARGE_MARK else 1f
    var markText by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(horizontal = NookSpacing.l, vertical = NookSpacing.m)) {
        Text(stringResource(R.string.control_journal_mark_hint), style = NookType.rowTitle, color = colors.textPrimary)
        Text(
            stringResource(
                when {
                    !recording -> R.string.control_journal_record_first
                    headUnit -> R.string.control_journal_mark_help_presets
                    else -> R.string.control_journal_mark_help
                },
            ),
            Modifier.padding(top = 2.dp),
            style = NookType.bodySmall,
            color = colors.textSecondary,
        )
        if (headUnit) {
            FlowRow(
                Modifier.fillMaxWidth().padding(top = NookSpacing.m),
                horizontalArrangement = Arrangement.spacedBy(NookSpacing.s),
                verticalArrangement = Arrangement.spacedBy(NookSpacing.s),
            ) {
                PRESETS.forEach { preset ->
                    val label = stringResource(preset)
                    NookButton(label, { onMark(label) }, variant = NookButtonVariant.Tonal, enabled = recording, scale = scale, textScale = 1f)
                }
            }
        }
        // One's own marker: the field and its send button on one line.
        Row(
            Modifier.fillMaxWidth().padding(top = NookSpacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NookSpacing.s),
        ) {
            NookTextField(
                value = markText,
                onValueChange = { markText = it.take(ControlJournal.MAX_MARK_LENGTH) },
                placeholder = { Text(stringResource(if (headUnit) R.string.control_journal_mark_own else R.string.control_journal_mark_example), style = if (headUnit) NookType.bodySmall else NookType.bodySmall.scaled(HINT), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                enabled = recording,
                modifier = Modifier.weight(1f),
            )
            NookButton(
                stringResource(R.string.control_journal_mark),
                {
                    onMark(markText)
                    markText = ""
                },
                variant = NookButtonVariant.Tonal,
                enabled = recording && markText.isNotBlank(),
                scale = scale,
                textScale = 1f,
            )
        }
    }
}

/** Settings → About → Diagnostics → the log: its latest records, the newest first. */
@Composable
internal fun JournalSettings() {
    val context = LocalContext.current
    val journal = remember(context) { context.appGraph.controlJournal }
    val revision by journal.revision.collectAsStateWithLifecycle()
    val lines by produceState<List<String>?>(null, revision) {
        if (value != null) delay(PREVIEW_DEBOUNCE_MS)
        value = withContext(Dispatchers.IO) { journal.tail(PREVIEW_LINES) }
    }
    val records = lines ?: return
    NookSettingsGroup {
        if (records.isEmpty()) {
            // The empty journal (design audit 5.6).
            NookEmptyState(stringResource(R.string.control_journal_empty))
        } else {
            Text(
                records.asReversed().joinToString("\n"),
                Modifier.padding(NookSpacing.l),
                style = NookType.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = LocalNookastColors.current.textPrimary,
            )
        }
    }
}

/** Settings → About → Diagnostics → Device details: the anonymous data that goes at the top of the log. */
@Composable
internal fun DeviceSettings() {
    val context = LocalContext.current
    val window = (LocalView.current.context as? Activity)?.window
    var revision by remember { mutableIntStateOf(0) }
    val device by produceState(emptyList<DeviceDiagnostics.Section>(), revision) {
        value = withContext(Dispatchers.IO) { DeviceDiagnostics.collect(context, window) }
    }
    NookSettingsFooter(stringResource(R.string.diagnostics_device_help))
    device.forEach { section ->
        NookSettingsGroup(label = section.title) {
            Text(
                section.lines.joinToString("\n"),
                Modifier.fillMaxWidth().padding(horizontal = NookSpacing.l, vertical = NookSpacing.m),
                style = NookType.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = LocalNookastColors.current.textPrimary,
            )
        }
    }
    NookSettingsGroup { NookActionRow(stringResource(R.string.diagnostics_device_refresh), { revision++ }) }
}

private suspend fun shareJournal(context: Context, journal: ControlJournal, signals: ControlJournal, window: android.view.Window?) {
    val file = withContext(Dispatchers.IO) {
        journal.exportTo(File(context.cacheDir, EXPORT_DIRECTORY), appendix = signals.readAll()).also { exported ->
            // The anonymous device data goes on top, as it stands now.
            exported.writeText(DeviceDiagnostics.format(DeviceDiagnostics.collect(context, window)) + "\n" + exported.readText())
        }
    }
    val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.diagnostics", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.control_journal_share_subject))
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(
        Intent.createChooser(send, context.getString(R.string.control_journal_share))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

private suspend fun copyJournal(context: Context, journal: ControlJournal, window: android.view.Window?): Int {
    val text = withContext(Dispatchers.IO) {
        DeviceDiagnostics.format(DeviceDiagnostics.collect(context, window)) + "\n" + journal.readAll()
    }
    // A clip travels through a binder transaction (about 1 MB); keep the newest records.
    val truncated = text.length > MAX_CLIP_CHARS
    val clipText = if (truncated) text.takeLast(MAX_CLIP_CHARS) else text
    val clip = ClipData.newPlainText(
        context.getString(R.string.control_journal_share_subject),
        clipText,
    )
    // Audio device names can include a name the user gave a Bluetooth device.
    if (Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    return if (truncated) R.string.control_journal_copied_tail else R.string.control_journal_copied
}

private const val PREVIEW_LINES = 200
private const val LARGE_MARK = 1.25f
private const val PREVIEW_DEBOUNCE_MS = 300L

/** The example in the field is 11 sp: at 13 its last word does not fit next to the button on a phone. */
private const val HINT = 11f / 13f
private const val MAX_CLIP_CHARS = 200_000
private const val EXPORT_DIRECTORY = "diagnostics-export"

private val PRESETS = listOf(
    R.string.control_journal_preset_wheel_next,
    R.string.control_journal_preset_wheel_previous,
    R.string.control_journal_preset_wheel_play_pause,
    R.string.control_journal_preset_screen_next,
    R.string.control_journal_preset_screen_previous,
    R.string.control_journal_preset_screen_play_pause,
    R.string.control_journal_preset_voice,
)
