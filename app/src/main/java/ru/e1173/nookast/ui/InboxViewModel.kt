package ru.e1173.nookast.ui

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import ru.e1173.nookast.R
import ru.e1173.nookast.app.actionErrorHandler
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.app.survivingStorageErrors
import ru.e1173.nookast.core.sync.InboxList
import ru.e1173.nookast.core.sync.InboxRepository
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.remote.QueueLoadError
import ru.e1173.nookast.sync.SyncWorkScheduler

/** The Feed's inbox (BL-070). [known] is false until Room answered: no switch flashes on the start. */
data class InboxUiState(
    val known: Boolean = false,
    val available: Boolean = false,
    /** The server answered at least once, so an empty list means «all done». */
    val loaded: Boolean = false,
    val entries: List<QueueListEntry> = emptyList(),
    val refreshing: Boolean = false,
    val error: QueueLoadError? = null,
)

class InboxViewModel(application: Application) : AndroidViewModel(application) {
    /** What a screen starts: a storage error is told to the user and does not close the app (BL-055). */
    private val actionScope = viewModelScope + application.actionErrorHandler("inbox")
    private val graph = application.appGraph
    private val inbox: InboxRepository get() = graph.syncRepository.inbox
    private val reading = MutableStateFlow(false to null as QueueLoadError?)
    private var refreshJob: Job? = null
    private var readAt = -FRESH_MS

    val state: StateFlow<InboxUiState> = combine(
        inbox.observe().survivingStorageErrors(application, "inbox").flowOn(Dispatchers.Default),
        reading,
    ) { list, (refreshing, error) -> list.toUi(refreshing, error) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxUiState())

    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = actionScope.launch {
            reading.value = true to null
            try {
                val failure = graph.syncEngine.refreshInbox()
                reading.value = false to failure?.toLoadError()
                if (failure == null) readAt = SystemClock.elapsedRealtime()
            } finally {
                reading.update { false to it.second }
            }
        }
    }

    fun refreshIfOld() {
        if (SystemClock.elapsedRealtime() - readAt >= FRESH_MS) refresh()
    }

    fun dismiss(episodeIds: List<Int>) = change {
        if (!inbox.dismiss(episodeIds)) return@change false
        graph.undoNotices.show(R.string.inbox_dismissed) { restore(episodeIds) }
        true
    }

    private fun restore(episodeIds: List<Int>) = change { inbox.restore(episodeIds) }

    private fun change(write: suspend () -> Boolean) {
        actionScope.launch {
            if (!withContext(Dispatchers.IO) { write() }) return@launch
            // The worker delivers what the open app could not (docs/SYNC.md §9).
            SyncWorkScheduler.enqueueImmediate(getApplication())
            graph.syncScheduler.requestSync()
        }
    }

    private companion object {
        const val FRESH_MS = 2 * 60_000L
    }
}

private fun InboxList.toUi(refreshing: Boolean, error: QueueLoadError?) = InboxUiState(
    known = true,
    available = available,
    loaded = loaded,
    entries = episodes.map { it.entry },
    refreshing = refreshing,
    error = error,
)
