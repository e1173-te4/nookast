package ru.e1173.nookast.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.LocalLargeRows
import ru.e1173.nookast.designsystem.NookActionRow
import ru.e1173.nookast.designsystem.NookBottomCard
import ru.e1173.nookast.designsystem.NookButton
import ru.e1173.nookast.designsystem.NookButtonVariant
import ru.e1173.nookast.designsystem.NookChoiceValue
import ru.e1173.nookast.designsystem.NookNavRow
import ru.e1173.nookast.designsystem.NookRows
import ru.e1173.nookast.designsystem.NookSettingRow
import ru.e1173.nookast.designsystem.NookStepperRow
import ru.e1173.nookast.designsystem.NookSwitchRow
import ru.e1173.nookast.designsystem.ScaledAlertDialog
import ru.e1173.nookast.player.PodcastSettingsModel
import ru.e1173.nookast.player.PodcastSettingsUi
import ru.e1173.nookast.player.PodcastSkip
import ru.e1173.nookast.player.SKIP_STEP_MAX_SECONDS
import ru.e1173.nookast.player.SoundParameters
import ru.e1173.nookast.player.nextSkip

/** What the podcast's page does to the subscription itself. */
internal class PodcastActions(
    val onChangeFeedUrl: () -> Unit,
    val onRefreshFromFeed: () -> Unit,
    val onUnsubscribe: () -> Unit,
)

/**
 * Everything one podcast has of its own, in one card from its gear (DEC-083, mockup A of section 3a): the
 * boost, the skips, the downloads on this phone and the three rare actions.
 */
@Composable
internal fun PodcastSettingsCard(
    podcastId: Int,
    podcastName: String,
    /** The podcast's half of a wide window; null where it fills the window. */
    pane: Rect?,
    largeControls: Boolean,
    /** The subscription's own actions; none over the player, where the card is about the sound of it. */
    actions: PodcastActions?,
    onDismiss: () -> Unit,
) {
    val model: PodcastSettingsModel = viewModel()
    val ui by model.ui.collectAsStateWithLifecycle()
    LaunchedEffect(podcastId) { model.open(podcastId) }
    val cleanup: PlayerSettingsViewModel = viewModel()
    var cleanupDialog by remember(podcastId) { mutableStateOf(false) }
    if (cleanupDialog) {
        val defaults by cleanup.settings.collectAsStateWithLifecycle()
        val (played, days) = remember(podcastId) { cleanup.podcastCleanup(podcastId) }
        PodcastDownloadCleanupDialog(
            defaultDeletePlayed = defaults.deletePlayedDownloads,
            defaultDeleteAfterDays = defaults.deleteDownloadsAfterDays,
            deletePlayed = played,
            deleteAfterDays = days,
            onChange = { newPlayed, newDays -> cleanup.setPodcastCleanup(podcastId, newPlayed, newDays) },
            onDismiss = { cleanupDialog = false },
        )
    }
    val scale = if (largeControls) 4f / 3f else 1f
    NookBottomCard(
        title = stringResource(R.string.podcast_settings),
        subtitle = podcastName,
        onDismiss = onDismiss,
        pane = pane,
        scale = scale,
    ) { close ->
        PodcastSettingsContent(
            ui = ui ?: PodcastSettingsUi(),
            podcastName = podcastName,
            // Read again when the dialog over the card closes.
            ownDownloads = remember(podcastId, cleanupDialog) { cleanup.podcastCleanup(podcastId) } != (null to null),
            scale = scale,
            onVolume = model::setVolume,
            onSkip = model::setSkip,
            onInInbox = model::setInInbox,
            onDeviceDownloads = { cleanupDialog = true },
            actions = actions?.let { PodcastActions({ close(it.onChangeFeedUrl) }, { close(it.onRefreshFromFeed) }, { close(it.onUnsubscribe) }) },
        )
    }
}

@Composable
internal fun ColumnScope.PodcastSettingsContent(
    ui: PodcastSettingsUi,
    podcastName: String,
    ownDownloads: Boolean,
    scale: Float,
    onVolume: (Int) -> Unit,
    onSkip: (PodcastSkip) -> Unit,
    onDeviceDownloads: () -> Unit,
    actions: PodcastActions?,
    onInInbox: (Boolean) -> Unit = {},
) {
    var confirmUnsubscribe by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    // The card is drawn larger in the car as a whole, and the rows with it.
    CompositionLocalProvider(LocalDensity provides Density(density.density * scale, density.fontScale), LocalLargeRows provides false) {
        // The rows bring their own insets: their words stand under the card's title, their lines reach its edge.
        NookRows(Modifier.outset(start = ROW_START, end = CARD_INSET)) {
            val louder = stringResource(R.string.sound_volume)
            NookStepperRow(
                title = louder,
                value = boostValue(ui.volumeDb),
                onStep = { up, _ -> onVolume((ui.volumeDb + if (up) 1 else -1).coerceIn(0, SoundParameters.MAX_VOLUME_DB)) },
                canDecrease = ui.volumeDb > 0,
                canIncrease = ui.volumeDb < SoundParameters.MAX_VOLUME_DB,
                decreaseDescription = stringResource(R.string.skip_less, louder),
                increaseDescription = stringResource(R.string.skip_more, louder),
                description = if (ui.limiterHolding) stringResource(R.string.sound_limiter_holding) else null,
            )
            SkipRow(stringResource(R.string.skip_start), ui.skip.startSeconds) { onSkip(ui.skip.copy(startSeconds = it)) }
            SkipRow(stringResource(R.string.skip_end), ui.skip.endSeconds) { onSkip(ui.skip.copy(endSeconds = it)) }
            ui.inInbox?.let { shown -> NookSwitchRow(stringResource(R.string.podcast_in_inbox), shown, onInInbox) }
            NookSettingRow(stringResource(R.string.device_cleanup_podcast), null, onClick = onDeviceDownloads) {
                NookChoiceValue(stringResource(if (ownDownloads) R.string.podcast_downloads_own else R.string.podcast_downloads_default))
            }
            if (actions != null) {
                NookActionRow(stringResource(R.string.podcast_refresh_from_feed), actions.onRefreshFromFeed)
                NookNavRow(stringResource(R.string.podcast_change_feed_url), actions.onChangeFeedUrl)
                NookActionRow(stringResource(R.string.podcast_unsubscribe_full), { confirmUnsubscribe = true }, destructive = true)
            }
        }
    }
    if (actions != null && confirmUnsubscribe) {
        ScaledAlertDialog(
            onDismissRequest = { confirmUnsubscribe = false },
            title = { Text(stringResource(R.string.podcast_unsubscribe_question, podcastName)) },
            dismissButton = {
                NookButton(stringResource(R.string.sync_cancel), { confirmUnsubscribe = false }, variant = NookButtonVariant.Text)
            },
            confirmButton = {
                NookButton(
                    text = stringResource(R.string.podcast_unsubscribe_confirm),
                    onClick = {
                        confirmUnsubscribe = false
                        actions.onUnsubscribe()
                    },
                    variant = NookButtonVariant.Text,
                )
            },
        )
    }
}

/** A skip: its value between the steps. */
@Composable
private fun SkipRow(title: String, seconds: Int, onChange: (Int) -> Unit) {
    NookStepperRow(
        title = title,
        value = skipLabel(seconds),
        onStep = { up, held -> onChange(nextSkip(seconds, up, held)) },
        canDecrease = seconds > 0,
        canIncrease = seconds < SKIP_STEP_MAX_SECONDS,
        decreaseDescription = stringResource(R.string.skip_less, title),
        increaseDescription = stringResource(R.string.skip_more, title),
    )
}

@Composable
internal fun skipLabel(seconds: Int): String = when {
    seconds == 0 -> stringResource(R.string.sound_off)
    seconds < 60 -> stringResource(R.string.skip_seconds, seconds)
    seconds % 60 == 0 -> stringResource(R.string.skip_minutes, seconds / 60)
    else -> stringResource(R.string.skip_minutes_seconds, seconds / 60, seconds % 60)
}

/** Lets the rows out of the card's side insets. */
private fun Modifier.outset(start: Dp, end: Dp) = layout { measurable, constraints ->
    val out = (start + end).roundToPx()
    val rows = measurable.measure(constraints.copy(minWidth = constraints.minWidth + out, maxWidth = constraints.maxWidth + out))
    layout(rows.width - out, rows.height) { rows.placeRelative(-start.roundToPx(), 0) }
}

private val ROW_START = 16.dp
private val CARD_INSET = 20.dp
