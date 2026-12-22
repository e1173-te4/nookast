package ru.e1173.nookast.ui

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import ru.e1173.nookast.R
import ru.e1173.nookast.app.actionErrorHandler
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.app.survivingStorageErrors
import ru.e1173.nookast.core.sync.HIDDEN_LABEL_MAX
import ru.e1173.nookast.core.sync.HiddenLabelChoice
import ru.e1173.nookast.core.sync.hiddenLabelInput
import ru.e1173.nookast.core.sync.hiddenLabelLength
import ru.e1173.nookast.core.sync.hiddenLabelName
import ru.e1173.nookast.designsystem.NookButton
import ru.e1173.nookast.designsystem.NookButtonVariant
import ru.e1173.nookast.designsystem.NookTextField
import ru.e1173.nookast.designsystem.ScaledAlertDialog
import ru.e1173.nookast.sync.SyncWorkScheduler

/** The text of the server label behind «Not listening» (DEC-092). */
class HiddenLabelViewModel(application: Application) : AndroidViewModel(application) {
    private val actionScope = viewModelScope + application.actionErrorHandler("hidden label")
    private val repository = application.appGraph.syncRepository

    /** Null while there is no server that keeps labels. */
    val label: StateFlow<HiddenLabelChoice?> = repository.observeHiddenLabel()
        .survivingStorageErrors(application, "hidden label")
        .stateIn(actionScope, SharingStarted.WhileSubscribed(5_000), null)

    fun choose(text: String, renameOld: Boolean) {
        actionScope.launch {
            val changed = withContext(Dispatchers.IO) { repository.chooseHiddenLabel(text, renameOld) }
            if (changed) SyncWorkScheduler.enqueueImmediate(getApplication())
        }
    }
}

@Composable
internal fun HiddenLabelPanel(touchTarget: Dp, model: HiddenLabelViewModel = viewModel()) {
    val label by model.label.collectAsStateWithLifecycle()
    label?.let { HiddenLabelEditor(it, touchTarget, model::choose) }
}

@Composable
internal fun HiddenLabelEditor(label: HiddenLabelChoice, touchTarget: Dp, onChoose: (String, Boolean) -> Unit) {
    // A name that came from the server replaces the draft.
    var draft by rememberSaveable(label.name) { mutableStateOf(label.name) }
    var asking by rememberSaveable(label.name) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val name = hiddenLabelName(draft)
    val changed = name != null && name != label.name
    val save = {
        if (name != null && changed) {
            focus.clearFocus()
            // Only another case is the same label for the server: nothing to ask about.
            if (label.marked > 0 && !name.equals(label.name, ignoreCase = true)) asking = true else onChoose(name, true)
        }
    }
    SettingsGroupLabel(R.string.hidden_label_title, modifier = Modifier.padding(top = 14.dp))
    SettingsPanel {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringResource(R.string.hidden_label_help),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NookTextField(
                value = draft,
                onValueChange = { draft = hiddenLabelInput(it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.hidden_label_field)) },
                supportingText = {
                    Text(
                        if (name == null) {
                            stringResource(R.string.hidden_label_empty)
                        } else {
                            stringResource(R.string.hidden_label_length, hiddenLabelLength(draft), HIDDEN_LABEL_MAX)
                        },
                    )
                },
                isError = name == null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NookButton(onClick = save, enabled = changed, modifier = Modifier.heightIn(min = touchTarget)) {
                    Text(stringResource(R.string.hidden_label_save))
                }
                if (changed) {
                    NookButton(
                        onClick = { draft = label.name },
                        variant = NookButtonVariant.Text,
                        modifier = Modifier.heightIn(min = touchTarget),
                    ) { Text(stringResource(R.string.sync_cancel)) }
                }
            }
        }
    }
    if (asking && name != null) {
        val answer = { rename: Boolean ->
            asking = false
            onChoose(name, rename)
        }
        ScaledAlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.hidden_label_rename_question)) },
            text = { Text(pluralStringResource(R.plurals.hidden_label_rename_help, label.marked, label.name, label.marked)) },
            dismissButton = {
                NookButton(stringResource(R.string.hidden_label_keep_old), { answer(false) }, variant = NookButtonVariant.Text)
            },
            confirmButton = {
                NookButton(stringResource(R.string.hidden_label_rename), { answer(true) }, variant = NookButtonVariant.Text)
            },
        )
    }
}
