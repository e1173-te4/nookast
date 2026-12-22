package ru.e1173.nookast.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.NookSnackbarHost

/** Something just done here that one tap takes back: [message] and what «Undo» runs. */
class UndoNotice(@StringRes val message: Int, val undo: () -> Unit)

/** The one line at the bottom, whoever put it there: the newest action is the one to undo. */
class UndoNotices {
    private val _current = MutableStateFlow<UndoNotice?>(null)
    val current: StateFlow<UndoNotice?> = _current.asStateFlow()

    fun show(@StringRes message: Int, undo: () -> Unit) {
        _current.value = UndoNotice(message, undo)
    }

    /** [notice] left the screen; a newer one keeps its place. */
    fun gone(notice: UndoNotice) {
        _current.compareAndSet(notice, null)
    }

    /** The account's data is gone, and with it everything there was to undo. */
    fun clear() {
        _current.value = null
    }
}

/** «Dismissed · Undo», «Episode hidden · Undo» and the like: one line for all of them. */
@Composable
internal fun UndoSnackbar(notices: UndoNotices, enabled: Boolean, modifier: Modifier = Modifier) {
    val current by notices.current.collectAsStateWithLifecycle()
    val notice = current.takeIf { enabled }
    val host = remember { SnackbarHostState() }
    val message = notice?.let { stringResource(it.message) }.orEmpty()
    val action = stringResource(R.string.undo_action)
    // Signed out: what was done in that account is not offered in the next one.
    LaunchedEffect(enabled) { if (!enabled) notices.clear() }
    LaunchedEffect(notice) {
        notice ?: return@LaunchedEffect
        val result = host.showSnackbar(message, action, duration = SnackbarDuration.Long)
        // Gone first: a second tap has nothing to undo any more.
        notices.gone(notice)
        if (result == SnackbarResult.ActionPerformed) notice.undo()
    }
    Box(modifier) { NookSnackbarHost(host) }
}
