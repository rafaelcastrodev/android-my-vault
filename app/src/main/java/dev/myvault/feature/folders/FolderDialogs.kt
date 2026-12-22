package dev.myvault.feature.folders

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.myvault.R
import kotlinx.coroutines.launch

object FolderDialogTags {
    const val NAME_DIALOG = "folder_name_dialog"
    const val NAME_FIELD = "folder_name_field"
    const val NAME_CONFIRM = "folder_name_confirm"
    const val NAME_CANCEL = "folder_name_cancel"
    const val DELETE_DIALOG = "folder_delete_dialog"
    const val DELETE_CONFIRM = "folder_delete_confirm"
    const val DELETE_CANCEL = "folder_delete_cancel"
}

/**
 * Adds `IME_FLAG_NO_PERSONALIZED_LEARNING` to every input connection opened
 * inside it (ADR 0017, D5): the keyboard is asked not to learn folder names.
 * The flag is a request; a keyboard may ignore it.
 */
object NoPersonalizedLearning : PlatformTextInputInterceptor {
    override suspend fun interceptStartInputMethod(
        request: PlatformTextInputMethodRequest,
        nextHandler: PlatformTextInputSession,
    ): Nothing {
        val private =
            object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo): InputConnection =
                    request.createInputConnection(outAttributes).also {
                        outAttributes.imeOptions =
                            outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    }
            }
        nextHandler.startInputMethod(private)
    }
}

/** Dialogs are separate windows: FLAG_SECURE is set on them explicitly (ADR 0009, D1). */
private fun secureDialog(dismissible: Boolean) =
    DialogProperties(
        dismissOnBackPress = dismissible,
        dismissOnClickOutside = dismissible,
        securePolicy = SecureFlagPolicy.SecureOn,
    )

/**
 * Create or rename (ADR 0017, D5): secure window, the text read from and
 * written to [state] (held by the ViewModel), autocorrect off and no
 * personalized learning requested from the keyboard.
 */
@Composable
fun FolderNameDialog(
    state: FolderNameDialogState,
    onTextChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val problem = state.problem
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = secureDialog(dismissible = !state.busy),
        modifier = Modifier.testTag(FolderDialogTags.NAME_DIALOG),
        title = {
            val title = if (state.renaming) R.string.folder_name_rename_title else R.string.folder_name_create_title
            Text(stringResource(title))
        },
        text = {
            InterceptPlatformTextInput(NoPersonalizedLearning) {
                OutlinedTextField(
                    value = state.text,
                    onValueChange = onTextChange,
                    label = { Text(stringResource(R.string.folder_name_label)) },
                    singleLine = true,
                    enabled = !state.busy,
                    isError = problem != null,
                    supportingText = problem?.let { { Text(stringResource(it.message())) } },
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done,
                        ),
                    keyboardActions = KeyboardActions(onDone = { onConfirm() }),
                    modifier = Modifier.focusRequester(focus).testTag(FolderDialogTags.NAME_FIELD),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !state.busy,
                modifier = Modifier.testTag(FolderDialogTags.NAME_CONFIRM),
            ) {
                Text(stringResource(confirmLabel(state.renaming)))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !state.busy,
                modifier = Modifier.testTag(FolderDialogTags.NAME_CANCEL),
            ) { Text(stringResource(R.string.action_cancel)) }
        },
    )
    LaunchedEffect(state) { focus.requestFocus() }
}

private fun confirmLabel(renaming: Boolean): Int =
    if (renaming) R.string.folder_name_rename_confirm else R.string.folder_name_create_confirm

private fun FolderNameProblem.message(): Int =
    when (this) {
        FolderNameProblem.EMPTY -> R.string.folder_name_empty
        FolderNameProblem.TOO_LONG -> R.string.folder_name_too_long
        FolderNameProblem.DUPLICATE -> R.string.folder_name_duplicate
        FolderNameProblem.NOT_FOUND -> R.string.folder_name_not_found
        FolderNameProblem.FAILED -> R.string.folder_name_failed
    }

/** Asks before deleting, with the number of items that become unfiled (RF-05). */
@Composable
fun FolderDeleteDialog(
    request: FolderDeleteRequest,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = secureDialog(dismissible = true),
        modifier = Modifier.testTag(FolderDialogTags.DELETE_DIALOG),
        title = { Text(stringResource(R.string.folder_delete_title, request.name.value)) },
        text = {
            Text(
                if (request.itemCount == 0) {
                    stringResource(R.string.folder_delete_empty)
                } else {
                    pluralStringResource(R.plurals.folder_delete_message, request.itemCount, request.itemCount)
                },
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag(FolderDialogTags.DELETE_CONFIRM)) {
                Text(stringResource(R.string.folder_delete_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag(FolderDialogTags.DELETE_CANCEL)) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/** Name dialog, delete confirmation and result snackbar of an [editor]. */
@Composable
fun FolderEditorDialogs(
    editor: FolderEditor,
    snackbar: SnackbarHostState,
) {
    val nameDialog by editor.nameDialog.collectAsState()
    val deleteRequest by editor.deleteRequest.collectAsState()
    val message by editor.message.collectAsState()
    nameDialog?.let { FolderNameDialog(it, editor::onNameChange, editor::confirmName, editor::dismissName) }
    deleteRequest?.let { FolderDeleteDialog(it, editor::confirmDelete, editor::dismissDelete) }
    val text =
        when (val current = message) {
            is FolderMessage.Deleted -> {
                if (current.itemCount == 0) {
                    stringResource(R.string.folder_deleted_empty)
                } else {
                    pluralStringResource(R.plurals.folder_deleted, current.itemCount, current.itemCount)
                }
            }

            FolderMessage.Failed -> {
                stringResource(R.string.folder_failed)
            }

            null -> {
                null
            }
        }
    ShowOnce(text, snackbar, editor::consumeMessage)
}

/** Shows [text] once in [snackbar] and marks it consumed; the snackbar outlives the message. */
@Composable
internal fun ShowOnce(
    text: String?,
    snackbar: SnackbarHostState,
    consume: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(text) {
        if (text != null) {
            scope.launch { snackbar.showSnackbar(text) }
            consume()
        }
    }
}
