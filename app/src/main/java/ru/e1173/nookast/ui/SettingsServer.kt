package ru.e1173.nookast.ui

import android.icu.text.TimeZoneNames
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.Locale
import java.util.TimeZone
import ru.e1173.nookast.R
import ru.e1173.nookast.data.remote.QueueLoadError
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookActionRow
import ru.e1173.nookast.designsystem.NookFixedColors
import ru.e1173.nookast.designsystem.NookNavRow
import ru.e1173.nookast.designsystem.NookRowFact
import ru.e1173.nookast.designsystem.NookSettingRow
import ru.e1173.nookast.designsystem.NookSettingsFooter
import ru.e1173.nookast.designsystem.NookSettingsGroup
import ru.e1173.nookast.designsystem.NookSpacing
import ru.e1173.nookast.designsystem.NookType

/** The link with the server in one line: what is wrong, or that all is sent. */
internal data class ServerStatus(val line: String, val calm: Boolean)

/** Settings → Server (DEC-105): what waits for the listener first, then the link and the account. */
@Composable
internal fun ServerSettings(serverUrl: String, queue: QueueUiState, onRefresh: () -> Unit, onSignOut: () -> Unit, onOpen: (SettingsSubpage) -> Unit) {
    val account: SyncAccountViewModel = viewModel()
    val sync by account.status.collectAsStateWithLifecycle()
    val deadLetters by account.deadLetters.collectAsStateWithLifecycle()
    val server: ServerSettingsViewModel = viewModel()
    val settings by server.state.collectAsStateWithLifecycle()
    LaunchedEffect(server) { server.load() }
    ServerSettingsContent(
        host = remember(serverUrl) { runCatching { serverUrl.toUri().host }.getOrNull() ?: serverUrl },
        status = serverStatus(queue, sync.needsSignIn),
        syncing = queue.isRefreshing,
        needsSignIn = sync.needsSignIn,
        deadLetters = deadLetters,
        server = settings,
        onSync = onRefresh,
        onSignOut = onSignOut,
        onRetry = account::retry,
        onDiscard = account::discard,
        onReload = server::load,
        onTimezone = { onOpen(SettingsSubpage.TIMEZONE) },
    )
}

@Composable
private fun serverStatus(queue: QueueUiState, needsSignIn: Boolean): ServerStatus {
    val pending = queue.pendingProgressCount + queue.pendingQueueCount + queue.pendingPodcastCount + queue.pendingSavedEpisodeCount
    val waiting = if (pending > 0) pluralStringResource(R.plurals.settings_pending_operations, pending, pending) else null
    // An error of the app says nothing about the server, but the listener should still see it. The row above
    // already says that the key is refused.
    val error = queue.error?.takeIf { !needsSignIn || it != QueueLoadError.AUTHENTICATION }?.let { stringResource(it.stringResource()) }
    return when {
        queue.isRefreshing -> ServerStatus(stringResource(R.string.settings_connection_checking), calm = error == null && pending == 0)
        error != null -> ServerStatus(listOfNotNull(error, waiting).joinToString("\n"), calm = false)
        waiting != null -> ServerStatus(waiting, calm = false)
        queue.syncNeedsAttention || needsSignIn -> ServerStatus(stringResource(R.string.settings_attention_required), calm = false)
        else -> ServerStatus(stringResource(R.string.settings_synchronized), calm = true)
    }
}

@Composable
internal fun ServerSettingsContent(
    host: String,
    status: ServerStatus,
    syncing: Boolean,
    needsSignIn: Boolean,
    deadLetters: List<DeadLetterUi>,
    server: ServerSettingsUiState,
    onSync: () -> Unit,
    onSignOut: () -> Unit,
    onRetry: (Long) -> Unit,
    onDiscard: (Long) -> Unit,
    onReload: () -> Unit,
    onTimezone: () -> Unit,
) {
    if (needsSignIn || deadLetters.isNotEmpty()) {
        NookSettingsGroup(label = stringResource(R.string.sync_attention_title)) {
            // Signing in again goes through the sign-out barrier; «keep» preserves the data.
            if (needsSignIn) SignInAgainRow(onSignOut)
            if (deadLetters.isNotEmpty()) DeadLettersRow(deadLetters, onRetry, onDiscard)
        }
    }
    NookSettingsGroup {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = NookSpacing.l, vertical = NookSpacing.m),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NookSpacing.m),
        ) {
            Box(Modifier.size(10.dp).background(if (status.calm) NookFixedColors.SyncedGreen else MaterialTheme.colorScheme.primary, CircleShape))
            Column(Modifier.weight(1f)) {
                Text(host, style = NookType.rowTitle, color = LocalNookastColors.current.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(status.line, Modifier.padding(top = 2.dp), style = NookType.bodySmall, color = LocalNookastColors.current.textSecondary)
            }
        }
        // With the key refused a sync cannot help.
        if (!needsSignIn) NookActionRow(stringResource(R.string.settings_sync_now), onSync, enabled = !syncing)
    }
    NookSettingsGroup(label = stringResource(R.string.settings_account)) {
        val title = stringResource(R.string.server_settings_timezone)
        val help = stringResource(R.string.server_settings_timezone_description)
        val zone = server.settings?.timezone
        if (zone != null) {
            NookNavRow(title, onTimezone, description = help, value = zoneCity(zone, LocalConfiguration.current.locales[0]))
        } else {
            ServerSettingUnavailable(title, server.loading, onReload)
        }
        NookActionRow(stringResource(R.string.settings_sign_out_title), onSignOut, destructive = true)
    }
}

/** Settings → Server → Time zone: the server's zone, and this device's when they differ. */
@Composable
internal fun TimezoneSettings() {
    val server: ServerSettingsViewModel = viewModel()
    val state by server.state.collectAsStateWithLifecycle()
    LaunchedEffect(server) { if (server.state.value.settings == null) server.load() }
    val device = remember { TimeZone.getDefault().id }
    TimezoneSettingsContent(state, device, { server.setTimezone(device) }, server::load)
}

@Composable
internal fun TimezoneSettingsContent(server: ServerSettingsUiState, deviceZone: String, onUseDevice: () -> Unit, onReload: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val title = stringResource(R.string.server_settings_timezone)
    val zone = server.settings?.timezone
    NookSettingsGroup(footer = stringResource(R.string.server_settings_timezone_description)) {
        if (zone == null) {
            ServerSettingUnavailable(title, server.loading, onReload)
        } else {
            NookSettingRow(zoneCity(zone, locale), null) { NookRowFact(zone) }
            if (zone != deviceZone) {
                NookActionRow(stringResource(R.string.server_settings_use_device_zone, zoneCity(deviceZone, locale)), onUseDevice, enabled = !server.saving)
            }
        }
    }
    if (server.failed) NookSettingsFooter(stringResource(R.string.server_settings_save_failed), error = true)
}

/** «Moscow» for Europe/Moscow, in the reader's language. */
internal fun zoneCity(zone: String, locale: Locale): String =
    runCatching { TimeZoneNames.getInstance(locale).getExemplarLocationName(zone) }.getOrNull()?.takeIf(String::isNotBlank)
        ?: zone.substringAfterLast('/').replace('_', ' ')

private fun QueueLoadError.stringResource(): Int = when (this) {
    QueueLoadError.AUTHENTICATION -> R.string.queue_error_authentication
    QueueLoadError.NETWORK -> R.string.queue_error_network
    QueueLoadError.SERVER -> R.string.queue_error_server
    QueueLoadError.INVALID_RESPONSE -> R.string.queue_error_invalid_response
    QueueLoadError.APP -> R.string.queue_error_app
}
