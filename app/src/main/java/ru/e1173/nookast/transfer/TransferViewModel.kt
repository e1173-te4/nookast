package ru.e1173.nookast.transfer

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import ru.e1173.nookast.BuildConfig
import ru.e1173.nookast.app.actionErrorHandler
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.data.local.SyncStore

/** Where the transfer stands, for the panel in Settings → Server. */
internal data class TransferUiState(
    /** Intents not yet on the server; the export waits until they are. */
    val pending: Int? = null,
    val deferred: Int = 0,
    val busy: Boolean = false,
    val message: TransferMessage? = null,
)

internal sealed interface TransferMessage {
    data object Exported : TransferMessage
    data class Imported(val settings: Int, val intents: Int, val otherAccount: Boolean) : TransferMessage
    data class Failed(val error: TransferError?) : TransferMessage
    data object PendingFirst : TransferMessage
}

/**
 * The transfer to the release package (plan 8.2): the debug app exports, the release app imports.
 * Both directions live in both builds, so the file can also restore a reinstall.
 */
internal class TransferViewModel(application: Application) : AndroidViewModel(application) {
    /** What a screen starts: a storage error is told to the user and does not close the app (BL-055). */
    private val actionScope = viewModelScope + application.actionErrorHandler("transfer")
    private val graph = application.appGraph
    private val _state = MutableStateFlow(TransferUiState())
    val state: StateFlow<TransferUiState> = _state.asStateFlow()

    init { refresh() }

    fun refresh() {
        actionScope.launch {
            val (pending, deferred) = withContext(Dispatchers.IO) {
                waiting() to graph.database.deferredEpisodeIntentDao().pendingCount()
            }
            _state.value = _state.value.copy(pending = pending, deferred = deferred)
        }
    }

    fun dismissMessage() {
        _state.value = _state.value.copy(message = null)
    }

    /** Changes the server has not taken yet, the podcasts' skips among them. */
    private suspend fun waiting(): Int = graph.syncRepository.pendingSummary().total +
        (graph.session.load()?.let { if (graph.podcastSkipSync.hasPending(it)) 1 else 0 } ?: 0)

    /** Writes the transfer file to [uri]; refused while anything still waits for the server. */
    fun export(uri: Uri) = run {
        val context = getApplication<Application>()
        if (waiting() > 0) return@run TransferMessage.PendingFirst
        val session = graph.session.load()
        val bundle = TransferBundle(
            formatVersion = TransferFormat.VERSION,
            createdAtMs = System.currentTimeMillis(),
            sourcePackage = context.packageName,
            sourceVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            serverUrl = session?.serverUrl,
            userId = session?.userId,
            preferences = TransferFormat.readPreferences(context),
            deferredIntents = TransferFormat.renumbered(graph.database.deferredEpisodeIntentDao().all()),
        )
        val stream = context.contentResolver.openOutputStream(uri, "wt") ?: return@run TransferMessage.Failed(null)
        stream.use { it.write(TransferFormat.encode(bundle).toByteArray(Charsets.UTF_8)) }
        TransferMessage.Exported
    }

    /**
     * Applies the file at [uri]: the settings always; the waiting RSS intents only into the same
     * account, never over an intent this install already has, and numbered so that anything done here is
     * newer ([SyncStore.importDeferredIntents]).
     */
    fun import(uri: Uri) = run {
        val context = getApplication<Application>()
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: return@run TransferMessage.Failed(null)
        val bundle = try {
            TransferFormat.decode(text)
        } catch (error: TransferException) {
            return@run TransferMessage.Failed(error.reason)
        }
        TransferFormat.writePreferences(context, bundle.preferences)
        val session = graph.session.load()
        val sameAccount = session != null && bundle.userId == session.userId &&
            bundle.serverUrl?.trimEnd('/') == session.serverUrl.trimEnd('/')
        var intents = 0
        if (sameAccount && bundle.deferredIntents.isNotEmpty()) {
            intents = SyncStore(graph.database).importDeferredIntents(bundle.deferredIntents)
        }
        TransferMessage.Imported(
            settings = bundle.preferences.values.sumOf { it.size },
            intents = intents,
            otherAccount = !sameAccount && bundle.deferredIntents.isNotEmpty(),
        )
    }

    private fun run(block: suspend () -> TransferMessage) {
        actionScope.launch {
            _state.value = _state.value.copy(busy = true, message = null)
            val message = runCatching { withContext(Dispatchers.IO) { block() } }.getOrElse { TransferMessage.Failed(null) }
            _state.value = _state.value.copy(busy = false, message = message)
            refresh()
        }
    }
}
