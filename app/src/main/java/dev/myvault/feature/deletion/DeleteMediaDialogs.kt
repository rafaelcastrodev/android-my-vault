package dev.myvault.feature.deletion

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.myvault.R
import dev.myvault.feature.folders.ShowOnce

object DeleteMediaTags {
    const val DIALOG = "delete_media_dialog"
    const val CONFIRM = "delete_media_confirm"
    const val CANCEL = "delete_media_cancel"
}

/**
 * Asks before a permanent deletion (ADR 0018, D2): how many items, that it
 * cannot be undone and that flash storage gives no guarantee of physical
 * erasure. A separate window, so FLAG_SECURE is set on it explicitly.
 */
@Composable
fun DeleteMediaDialog(
    count: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        modifier = Modifier.testTag(DeleteMediaTags.DIALOG),
        title = { Text(pluralStringResource(R.plurals.delete_media_title, count, count)) },
        text = { Text(pluralStringResource(R.plurals.delete_media_message, count, count)) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag(DeleteMediaTags.CONFIRM)) {
                Text(stringResource(R.string.delete_media_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag(DeleteMediaTags.CANCEL)) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/** The snackbar text of a deletion result (ADR 0018, D5). */
@Composable
fun deleteMessageText(message: DeleteMessage?): String? =
    when (message) {
        is DeleteMessage.Deleted -> {
            when {
                message.count == 0 -> {
                    stringResource(R.string.delete_media_none)
                }

                message.filesPending -> {
                    pluralStringResource(
                        R.plurals.delete_media_done_pending,
                        message.count,
                        message.count,
                    )
                }

                else -> {
                    pluralStringResource(R.plurals.delete_media_done, message.count, message.count)
                }
            }
        }

        DeleteMessage.ImportBusy -> {
            stringResource(R.string.delete_media_import_busy)
        }

        DeleteMessage.Failed -> {
            stringResource(R.string.delete_media_failed)
        }

        null -> {
            null
        }
    }

/**
 * Confirmation of [deletion]. With [showOutcome], the result is shown once
 * in [snackbar] and consumed here (grids); the viewer and the player handle
 * the outcome themselves, since they may close.
 */
@Composable
fun DeleteMediaHost(
    deletion: MediaDeletion,
    snackbar: SnackbarHostState,
    showOutcome: Boolean = true,
) {
    val pending by deletion.pending.collectAsState()
    pending?.let { DeleteMediaDialog(it.size, deletion::confirm, deletion::dismiss) }
    if (showOutcome) {
        val outcome by deletion.outcome.collectAsState()
        ShowOnce(deleteMessageText(outcome?.message), snackbar, deletion::consumeOutcome)
    }
}

/** Messages left by a route that closed after deleting (player, last photo of the viewer). */
@Composable
fun DeletionNoticesHost(
    notices: DeletionNotices,
    snackbar: SnackbarHostState,
) {
    val message by notices.message.collectAsState()
    ShowOnce(deleteMessageText(message), snackbar, notices::consume)
}
