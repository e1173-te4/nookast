package ru.e1173.nookast

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import ru.e1173.nookast.auth.LoginViewModel
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.diagnostics.ControlJournal
import ru.e1173.nookast.diagnostics.ControlJournalFormat
import ru.e1173.nookast.diagnostics.DeviceSnapshot
import ru.e1173.nookast.diagnostics.ExitKind
import ru.e1173.nookast.diagnostics.ExitReasonReports
import ru.e1173.nookast.diagnostics.ExitReport
import ru.e1173.nookast.ui.NookastRoot
import ru.e1173.nookast.ui.QueueViewModel
import ru.e1173.nookast.ui.CrashRecoveryScreen
import ru.e1173.nookast.ui.theme.NookastTheme
import ru.e1173.nookast.player.PlaybackViewModel
import ru.e1173.nookast.preferences.AppPreferencesViewModel

class MainActivity : ComponentActivity() {
    private var openNowPlayingRequest by mutableLongStateOf(0L)
    private var exitReport by mutableStateOf<ExitReport?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The request survives recreation with the counter the UI compares against (U-07).
        openNowPlayingRequest = savedInstanceState?.getLong(STATE_OPEN_NOW_PLAYING) ?: 0L
        consumeLaunchIntent(intent)
        enableEdgeToEdge()
        ru.e1173.nookast.diagnostics.FrameRecorder.follow(this, appGraph.controlJournal)
        val crashStore = CrashReportStore(this)
        val exitReports = ExitReasonReports(this)
        val savedCrashReport = crashStore.read()
        if (savedCrashReport == null) {
            // An ANR or a native crash leaves no file: the system's record of the exit stands in.
            // Reading it is a call to the system and maybe a trace, so it stays off the first frame.
            lifecycleScope.launch { exitReport = withContext(Dispatchers.IO) { exitReports.read() } }
        }
        setContent {
            val appPreferencesViewModel: AppPreferencesViewModel = viewModel()
            val displayPreferences by appPreferencesViewModel.state.collectAsStateWithLifecycle()
            NookastTheme(themeMode = displayPreferences.themeMode, palette = displayPreferences.palette) {
                val shownExit = exitReport
                val pendingCrashReport = savedCrashReport ?: shownExit?.text
                if (pendingCrashReport != null) {
                    CrashRecoveryScreen(
                        report = pendingCrashReport,
                        froze = savedCrashReport == null && shownExit?.kind == ExitKind.FROZE,
                        onRetry = {
                            lifecycleScope.launch {
                                withContext(Dispatchers.IO) {
                                    crashStore.clear()
                                    if (shownExit != null) exitReports.markHandled(shownExit) else exitReports.markCrashHandled()
                                }
                                recreate()
                            }
                        },
                    )
                    return@NookastTheme
                }
                val configuration = LocalConfiguration.current
                val windowSize = LocalWindowInfo.current.containerSize
                val snapshot = remember(
                    windowSize,
                    configuration.smallestScreenWidthDp,
                    configuration.densityDpi,
                    configuration.fontScale,
                ) {
                    DeviceSnapshot.capture(
                        activity = this,
                        windowWidthPx = windowSize.width,
                        windowHeightPx = windowSize.height,
                    )
                }
                val loginViewModel: LoginViewModel = viewModel()
                val queueViewModel: QueueViewModel = viewModel()
                val playbackViewModel: PlaybackViewModel = viewModel()
                LaunchedEffect(playbackViewModel) {
                    // Let Compose publish the local-first frame before Media3 service startup.
                    withFrameNanos { }
                    yield()
                    playbackViewModel.connect()
                }
                NookastRoot(
                    snapshot = snapshot,
                    viewModel = loginViewModel,
                    queueViewModel = queueViewModel,
                    playbackViewModel = playbackViewModel,
                    displayPreferences = displayPreferences,
                    onThemeModeChanged = appPreferencesViewModel::setThemeMode,
                    onPodcastSortModeChanged = appPreferencesViewModel::setPodcastSortMode,
                    onPodcastViewModeChanged = appPreferencesViewModel::setPodcastViewMode,
                    onPodcastDescriptionCollapsedChanged =
                        appPreferencesViewModel::setPodcastDescriptionCollapsed,
                    onPodcastHidePlayedChanged = appPreferencesViewModel::setPodcastHidePlayed,
                    openNowPlayingRequest = openNowPlayingRequest,
                )
            }
        }
    }

    // Platform Activity method; androidx.core only re-declares it, so the restriction is a lint
    // false positive for an override that calls super.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Printing keys are redacted: they may be characters typed into a text field.
        appGraph.controlJournal.record(ControlJournal.Category.ACTIVITY_KEY) {
            ControlJournalFormat.keyEvent(event, redactText = true)
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeLaunchIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(STATE_OPEN_NOW_PLAYING, openNowPlayingRequest)
    }

    /** A one-shot request: the action is cleared once taken, so a recreated activity does not repeat it. */
    private fun consumeLaunchIntent(intent: Intent?) {
        if (ru.e1173.nookast.designsystem.GlassDebug.enabled) intent?.getStringExtra(EXTRA_DEBUG_GLASS)?.let { ru.e1173.nookast.designsystem.GlassDebug.mode = it }
        if (intent?.action == ACTION_SHOW_UPDATE) {
            ru.e1173.nookast.update.Updater.requestPrompt()
            intent.action = null
        }
        if (intent?.action == ACTION_OPEN_NOW_PLAYING) {
            openNowPlayingRequest += 1L
            intent.action = null
        }
    }

    companion object {
        const val ACTION_OPEN_NOW_PLAYING = "ru.e1173.nookast.action.OPEN_NOW_PLAYING"
        const val ACTION_SHOW_UPDATE = "ru.e1173.nookast.action.SHOW_UPDATE"

        /** Debug builds: the glass to draw, see [ru.e1173.nookast.designsystem.GlassDebug]. */
        const val EXTRA_DEBUG_GLASS = "nookast.glass"
        const val OPEN_NOW_PLAYING_REQUEST_CODE = 41
        private const val STATE_OPEN_NOW_PLAYING = "open_now_playing_request"
    }
}
