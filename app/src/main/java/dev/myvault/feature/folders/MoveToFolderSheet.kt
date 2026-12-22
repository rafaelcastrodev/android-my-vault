package dev.myvault.feature.folders

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import dev.myvault.R
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.domain.model.FolderSummary

object MoveSheetTags {
    const val SHEET = "move_sheet"
    const val UNFILED = "move_unfiled"
    const val NEW_FOLDER = "move_new_folder"

    /** One destination; the id is a random UUID. */
    fun folder(id: String): String = "move_folder_$id"
}

/**
 * The "Mover para pasta" sheet of [mover], its "Nova pasta…" dialog and the
 * result snackbar (ADR 0017, D3/D4). The sheet is a separate window with
 * FLAG_SECURE.
 */
@Composable
fun MoveToFolderHost(
    mover: FolderMover,
    snackbar: SnackbarHostState,
) {
    val pending by mover.pending.collectAsState()
    val busy by mover.busy.collectAsState()
    val nameDialog by mover.editor.nameDialog.collectAsState()
    val message by mover.message.collectAsState()
    if (pending != null) {
        MoveToFolderSheet(
            folders = mover.folders.collectAsLazyPagingItems(),
            keys = mover.keys,
            busy = busy,
            onUnfiled = mover::moveToUnfiled,
            onFolder = { mover.moveTo(it.folder) },
            onNewFolder = mover::startNewFolder,
            onDismiss = mover::dismiss,
        )
    }
    nameDialog?.let {
        FolderNameDialog(it, mover.editor::onNameChange, mover.editor::confirmName, mover.editor::dismissName)
    }
    val unfiled = stringResource(R.string.folders_unfiled)
    val text =
        when (val current = message) {
            is MoveMessage.Moved -> {
                pluralStringResource(
                    R.plurals.move_done,
                    current.itemCount,
                    current.itemCount,
                    current.destination?.value ?: unfiled,
                )
            }

            MoveMessage.FolderGone -> {
                stringResource(R.string.move_folder_gone)
            }

            MoveMessage.Failed -> {
                stringResource(R.string.move_failed)
            }

            null -> {
                null
            }
        }
    ShowOnce(text, snackbar, mover::consumeMessage)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoveToFolderSheet(
    folders: LazyPagingItems<FolderSummary>,
    keys: OpaqueKeys,
    busy: Boolean,
    onUnfiled: () -> Unit,
    onFolder: (FolderSummary) -> Unit,
    onNewFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
        modifier = Modifier.testTag(MoveSheetTags.SHEET),
    ) {
        Text(
            text = stringResource(R.string.move_sheet_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = VaultTheme.spacing.medium, vertical = VaultTheme.spacing.small),
        )
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.fillMaxWidth()) {
            item(key = "unfiled") {
                ListItem(
                    onClick = onUnfiled,
                    enabled = !busy,
                    leadingContent = { Icon(painterResource(VaultIcons.Inbox), contentDescription = null) },
                    modifier = Modifier.testTag(MoveSheetTags.UNFILED),
                ) { Text(stringResource(R.string.folders_unfiled)) }
            }
            items(count = folders.itemCount, key = folders.itemKey { keys.of(it.id) }) { index ->
                val folder = folders[index] ?: return@items
                ListItem(
                    onClick = { onFolder(folder) },
                    enabled = !busy,
                    supportingContent = { Text(countText(folder.itemCount)) },
                    leadingContent = { Icon(painterResource(VaultIcons.Folder), contentDescription = null) },
                    modifier = Modifier.testTag(MoveSheetTags.folder(folder.id)),
                ) { Text(folder.folder.name.value) }
            }
            item(key = "new_folder") {
                ListItem(
                    onClick = onNewFolder,
                    enabled = !busy,
                    leadingContent = { Icon(painterResource(VaultIcons.Add), contentDescription = null) },
                    modifier = Modifier.testTag(MoveSheetTags.NEW_FOLDER),
                ) { Text(stringResource(R.string.move_new_folder)) }
            }
        }
    }
}
