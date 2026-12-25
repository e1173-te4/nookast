package ru.e1173.nookast.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import ru.e1173.nookast.app.actionErrorHandler
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.data.remote.ServerSettings
import ru.e1173.nookast.data.remote.ServerSettingsClient

data class ServerSettingsUiState(
    val settings: ServerSettings? = null,
    val loading: Boolean = false,
    val saving: Boolean = false,
    /** The server refused the last change; a load that failed leaves [settings] as they were. */
    val failed: Boolean = false,
)

/**
 * The "Stored on the server" panel. A change is shown at once and rolled back if the server
 * refuses it, so the panel never claims a value the server does not hold.
 */
class ServerSettingsViewModel(application: Application) : AndroidViewModel(application) {
    /** What a screen starts: a storage error is told to the user and does not close the app (BL-055). */
    private val actionScope = viewModelScope + application.actionErrorHandler("server settings")
    private val sessionStore = application.appGraph.session
    private val client = ServerSettingsClient()
    private val mutableState = MutableStateFlow(ServerSettingsUiState())
    val state: StateFlow<ServerSettingsUiState> = mutableState.asStateFlow()

    /** Counts the changes: what was read before one of them is older than what the panel shows. */
    private var changes = 0

    fun load() {
        if (mutableState.value.loading || mutableState.value.saving) return
        val before = changes
        mutableState.update { it.copy(loading = true) }
        actionScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val session = sessionStore.load() ?: return@withContext null
                runCatching { client.fetch(session) }.getOrNull()
            }
            mutableState.update {
                it.copy(settings = loaded?.takeIf { changes == before } ?: it.settings, loading = false, failed = it.failed && loaded == null)
            }
        }
    }

    fun setAutoCompleteSeconds(seconds: Int) =
        change({ copy(autoCompleteSeconds = seconds) }) { client.setAutoCompleteSeconds(it, seconds) }

    fun setTimezone(timezone: String) = change({ copy(timezone = timezone) }) { client.setTimezone(it, timezone) }

    private fun change(apply: ServerSettings.() -> ServerSettings, send: (AuthSession) -> Unit) {
        val before = mutableState.value.settings ?: return
        changes++
        mutableState.update { it.copy(settings = before.apply(), saving = true) }
        actionScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val session = sessionStore.load() ?: return@withContext false
                runCatching { send(session) }.isSuccess
            }
            mutableState.update {
                if (ok) it.copy(saving = false, failed = false) else it.copy(settings = before, saving = false, failed = true)
            }
        }
    }
}
