package ru.e1173.nookast.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookBottomCard
import ru.e1173.nookast.designsystem.NookButton
import ru.e1173.nookast.designsystem.NookButtonVariant
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookRowDivider
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookStepper
import ru.e1173.nookast.designsystem.NookSwitch
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.ScaledAlertDialog
import ru.e1173.nookast.player.PodcastSettingsModel
import ru.e1173.nookast.player.PodcastSettingsUi
import ru.e1173.nookast.player.PodcastSkip
import ru.e1173.nookast.player.SKIP_STEP_MAX_SECONDS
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
    val colors = LocalNookastColors.current
    var confirmUnsubscribe by remember { mutableStateOf(false) }
    BoostSlider(ui.volumeDb, scale, onVolume)
    if (ui.limiterHolding) LimiterLine(scale)
    NookRowDivider()
    SkipRow(stringResource(R.string.skip_start), ui.skip.startSeconds, scale) { onSkip(ui.skip.copy(startSeconds = it)) }
    SkipRow(stringResource(R.string.skip_end), ui.skip.endSeconds, scale) { onSkip(ui.skip.copy(endSeconds = it)) }
    NookRowDivider()
    Row(
        Modifier.cardRow(scale, onDeviceDownloads),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.device_cleanup_podcast), Modifier.weight(1f), style = NookType.rowTitle.scaled(scale), color = colors.textPrimary)
        Text(
            stringResource(if (ownDownloads) R.string.podcast_downloads_own else R.string.podcast_downloads_default),
            style = NookType.bodySmall.scaled(scale),
            color = if (ownDownloads) colors.accentText else colors.textSecondary,
        )
        Icon(NookIcons.ChevronRight, null, Modifier.padding(start = 4.dp * scale).size(16.dp * scale), tint = colors.textSecondary)
    }
    ui.inInbox?.let { shown -> InboxRow(shown, scale, onInInbox) }
    if (actions == null) return
    NookRowDivider()
    ActionRow(stringResource(R.string.podcast_change_feed_url), NookIcons.Feed, scale, onClick = actions.onChangeFeedUrl)
    ActionRow(stringResource(R.string.podcast_refresh_from_feed), NookIcons.Refresh, scale, onClick = actions.onRefreshFromFeed)
    ActionRow(stringResource(R.string.podcast_unsubscribe_full), NookIcons.Close, scale, MaterialTheme.colorScheme.error) { confirmUnsubscribe = true }
    if (confirmUnsubscribe) {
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

/** Whether the podcast's new episodes come to the inbox (PinePods 0.9.3). */
@Composable
private fun InboxRow(shown: Boolean, scale: Float, onChange: (Boolean) -> Unit) {
    val colors = LocalNookastColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(NookShapes.s)
            .toggleable(shown, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 56.dp * scale),
        horizontalArrangement = Arrangement.spacedBy(16.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.podcast_in_inbox), style = NookType.rowTitle.scaled(scale), color = colors.textPrimary)
            Text(stringResource(R.string.podcast_in_inbox_hint), style = NookType.bodySmall.scaled(scale), color = colors.textSecondary)
        }
        NookSwitch(checked = shown, onCheckedChange = null)
    }
}

/** A skip: its name, its value under it, and the steps. */
@Composable
private fun SkipRow(title: String, seconds: Int, scale: Float, onChange: (Int) -> Unit) {
    val colors = LocalNookastColors.current
    val value = skipLabel(seconds)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp * scale),
        horizontalArrangement = Arrangement.spacedBy(16.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = NookType.rowTitle.scaled(scale), color = colors.textPrimary)
            Text(
                value,
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = NookType.bodySmall.scaled(scale),
                color = if (seconds > 0) colors.accentText else colors.textSecondary,
            )
        }
        NookStepper(
            onStep = { up, held -> onChange(nextSkip(seconds, up, held)) },
            canDecrease = seconds > 0,
            canIncrease = seconds < SKIP_STEP_MAX_SECONDS,
            decreaseDescription = stringResource(R.string.skip_less, title),
            increaseDescription = stringResource(R.string.skip_more, title),
            valueDescription = value,
            scale = scale,
        )
    }
}

@Composable
internal fun skipLabel(seconds: Int): String = when {
    seconds == 0 -> stringResource(R.string.sound_off)
    seconds < 60 -> stringResource(R.string.skip_seconds, seconds)
    seconds % 60 == 0 -> stringResource(R.string.skip_minutes, seconds / 60)
    else -> stringResource(R.string.skip_minutes_seconds, seconds / 60, seconds % 60)
}

@Composable
private fun ActionRow(text: String, icon: ImageVector, scale: Float, color: Color? = null, onClick: () -> Unit) {
    val colors = LocalNookastColors.current
    Row(
        Modifier.cardRow(scale, onClick),
        horizontalArrangement = Arrangement.spacedBy(14.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp * scale), tint = color ?: colors.accentText)
        Text(text, style = NookType.body.scaled(scale), color = color ?: colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Modifier.cardRow(scale: Float, onClick: () -> Unit): Modifier =
    fillMaxWidth().clip(NookShapes.s).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp * scale)
