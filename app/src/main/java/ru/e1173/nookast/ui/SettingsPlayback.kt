package ru.e1173.nookast.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.NookButtonRow
import ru.e1173.nookast.designsystem.NookChoice
import ru.e1173.nookast.designsystem.NookChoiceRow
import ru.e1173.nookast.designsystem.NookSettingRow
import ru.e1173.nookast.designsystem.NookSettingsFooter
import ru.e1173.nookast.designsystem.NookSettingsGroup
import ru.e1173.nookast.designsystem.NookStepperRow
import ru.e1173.nookast.player.PlaybackPreferences
import ru.e1173.nookast.player.PlaybackUiState

/** Settings → Playback (DEC-105): the skip buttons and when an episode counts as finished. */
@Composable
internal fun PlaybackSettings(playback: PlaybackUiState, onSeekBack: (Int) -> Unit, onSeekForward: (Int) -> Unit) {
    val server: ServerSettingsViewModel = viewModel()
    val state by server.state.collectAsStateWithLifecycle()
    val player: PlayerSettingsViewModel = viewModel()
    val settings by player.settings.collectAsStateWithLifecycle()
    LaunchedEffect(server) { server.load() }
    PlaybackSettingsContent(
        seekBack = playback.seekBackSeconds,
        seekForward = playback.seekForwardSeconds,
        breakRewind = settings.rewindAfterBreakSeconds,
        server = state,
        onSeekBack = onSeekBack,
        onSeekForward = onSeekForward,
        onBreakRewind = player::setRewindAfterBreakSeconds,
        onAutoComplete = server::setAutoCompleteSeconds,
        onReload = server::load,
    )
}

@Composable
internal fun PlaybackSettingsContent(
    seekBack: Int,
    seekForward: Int,
    breakRewind: Int,
    server: ServerSettingsUiState,
    onSeekBack: (Int) -> Unit,
    onSeekForward: (Int) -> Unit,
    onBreakRewind: (Int) -> Unit,
    onAutoComplete: (Int) -> Unit,
    onReload: () -> Unit,
) {
    NookSettingsGroup(label = stringResource(R.string.settings_seek_intervals)) {
        SeekRow(stringResource(R.string.settings_seek_back_title), seekBack, onSeekBack)
        SeekRow(stringResource(R.string.settings_seek_forward_title), seekForward, onSeekForward)
    }
    // How far back an episode goes on after more than a day (BL-120).
    NookSettingsGroup(label = stringResource(R.string.settings_after_break)) {
        val never = stringResource(R.string.settings_break_rewind_never)
        NookChoiceRow(
            title = stringResource(R.string.settings_break_rewind_title),
            choices = PlaybackPreferences.REWIND_AFTER_BREAK_CHOICES.map { NookChoice(it, if (it == 0) never else skipLabel(it)) },
            selected = breakRewind,
            onChoose = onBreakRewind,
            description = stringResource(R.string.settings_break_rewind_description),
        )
    }
    NookSettingsGroup(label = stringResource(R.string.settings_episode_end), footer = stringResource(R.string.server_settings_auto_complete_footer)) {
        val title = stringResource(R.string.server_settings_auto_complete)
        val help = stringResource(R.string.server_settings_auto_complete_description)
        val stored = server.settings?.autoCompleteSeconds
        when {
            stored != null -> NookChoiceRow(
                title = title,
                choices = AUTO_COMPLETE_CHOICES.map { NookChoice(it, skipLabel(it)) },
                selected = stored,
                onChoose = onAutoComplete,
                description = help,
                // The web app may have set a time this menu does not have.
                shown = skipLabel(stored),
            )
            else -> ServerSettingUnavailable(title, server.loading, onReload)
        }
    }
    if (server.failed) NookSettingsFooter(stringResource(R.string.server_settings_save_failed), error = true)
}

/** A setting PinePods keeps, before the server has told it. */
@Composable
internal fun ServerSettingUnavailable(title: String, loading: Boolean, onReload: () -> Unit) {
    if (loading) {
        NookSettingRow(title, stringResource(R.string.server_settings_loading))
    } else {
        NookButtonRow(title, stringResource(R.string.refresh), onReload, description = stringResource(R.string.server_settings_unavailable))
    }
}

@Composable
private fun SeekRow(title: String, seconds: Int, onChange: (Int) -> Unit) {
    NookStepperRow(
        title = title,
        value = stringResource(R.string.skip_seconds, seconds),
        onStep = { up, _ -> onChange(nextSeek(seconds, up)) },
        canDecrease = seconds > PlaybackPreferences.MIN_SEEK_SECONDS,
        canIncrease = seconds < PlaybackPreferences.MAX_SEEK_SECONDS,
        decreaseDescription = stringResource(R.string.skip_less, title),
        increaseDescription = stringResource(R.string.skip_more, title),
    )
}

/** The next multiple of five: 17 seconds left by the former slider go to 20 or 15. */
internal fun nextSeek(seconds: Int, up: Boolean): Int {
    val next = if (up) (seconds / SEEK_STEP + 1) * SEEK_STEP else (seconds - 1) / SEEK_STEP * SEEK_STEP
    return next.coerceIn(PlaybackPreferences.MIN_SEEK_SECONDS, PlaybackPreferences.MAX_SEEK_SECONDS)
}

private const val SEEK_STEP = 5
private val AUTO_COMPLETE_CHOICES = listOf(0, 30, 60, 120, 300)
