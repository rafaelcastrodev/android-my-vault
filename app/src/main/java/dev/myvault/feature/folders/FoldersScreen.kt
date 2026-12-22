package dev.myvault.feature.folders

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import dev.myvault.R
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.component.VaultTopBar
import dev.myvault.core.designsystem.component.VaultTopBarAction
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.FolderSummary
import dev.myvault.domain.model.MediaScope

object FoldersTags {
    const val LIST = "folders_list"
    const val CREATE = "folders_create"
    const val UNFILED = "folders_unfiled"
    const val EMPTY_HINT = "folders_empty_hint"
    const val RENAME = "folders_rename"
    const val DELETE = "folders_delete"
    const val LOAD_ERROR = "folders_load_error"

    /** One folder row; the id is a random UUID (no name). */
    fun folder(id: String): String = "folders_folder_$id"

    fun menu(id: String): String = "folders_menu_$id"
}

/** A popup is a separate window too: FLAG_SECURE on the row menu (ADR 0009, D1). */
internal val securePopup = PopupProperties(focusable = true, securePolicy = SecureFlagPolicy.SecureOn)

@Composable
fun FoldersRoute(
    onOpenFolder: (MediaScope) -> Unit,
    onLock: () -> Unit,
    viewModel: FoldersViewModel = viewModel(factory = FoldersViewModel.Factory),
) {
    val folders = viewModel.folders.collectAsLazyPagingItems()
    val unfiled by viewModel.unfiledCount.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    FoldersScreen(
        folders = folders,
        keys = viewModel.keys,
        unfiledCount = unfiled,
        snackbar = snackbar,
        onOpen = onOpenFolder,
        onCreate = { viewModel.editor.startCreate() },
        onRename = viewModel.editor::startRename,
        onDelete = { viewModel.editor.requestDelete(it.id) },
        onLock = onLock,
    )
    FolderEditorDialogs(viewModel.editor, snackbar)
}

/**
 * Virtual folders (spec 9.3, ADR 0017 D1): "Sem pasta" first, then the
 * folders by name with their counts, a FAB to create one and rename/delete
 * in each row's menu. Tapping a row opens its grid.
 */
@Composable
fun FoldersScreen(
    folders: LazyPagingItems<FolderSummary>,
    keys: OpaqueKeys,
    unfiledCount: Int?,
    snackbar: SnackbarHostState,
    onOpen: (MediaScope) -> Unit,
    onCreate: () -> Unit,
    onRename: (Folder) -> Unit,
    onDelete: (Folder) -> Unit,
    onLock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            VaultTopBar(
                title = stringResource(R.string.folders_title),
                actions = {
                    VaultTopBarAction(
                        icon = VaultIcons.Lock,
                        contentDescription = stringResource(R.string.action_lock),
                        onClick = onLock,
                    )
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onCreate,
                icon = { Icon(painter = painterResource(VaultIcons.Add), contentDescription = null) },
                text = { Text(text = stringResource(R.string.folders_create)) },
                modifier = Modifier.testTag(FoldersTags.CREATE),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                contentPadding = PaddingValues(bottom = FAB_CLEARANCE),
                modifier = Modifier.widthIn(max = VaultTheme.spacing.contentMaxWidth).testTag(FoldersTags.LIST),
            ) {
                item(key = "unfiled", contentType = "unfiled") {
                    ListItem(
                        onClick = { onOpen(MediaScope.Unfiled) },
                        supportingContent = { Text(countText(unfiledCount)) },
                        leadingContent = { Icon(painterResource(VaultIcons.Inbox), contentDescription = null) },
                        modifier = Modifier.testTag(FoldersTags.UNFILED),
                    ) { Text(stringResource(R.string.folders_unfiled)) }
                    HorizontalDivider()
                }
                items(
                    count = folders.itemCount,
                    key = folders.itemKey { keys.of(it.id) },
                    contentType = { "folder" },
                ) { index ->
                    val folder = folders[index] ?: return@items
                    FolderRow(folder, onOpen, onRename, onDelete)
                }
                footer(folders)
            }
        }
    }
}

/**
 * "Nenhum item", "1 item", "2 itens". Zero has its own string: in pt-BR the
 * plural rules put 0 in the "one" category ("0 item").
 */
@Composable
internal fun countText(count: Int?): String =
    when (count) {
        null -> stringResource(R.string.folders_count_unknown)
        0 -> stringResource(R.string.folders_count_none)
        else -> pluralStringResource(R.plurals.folders_item_count, count, count)
    }

@Composable
private fun FolderRow(
    summary: FolderSummary,
    onOpen: (MediaScope) -> Unit,
    onRename: (Folder) -> Unit,
    onDelete: (Folder) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val folder = summary.folder
    ListItem(
        onClick = { onOpen(MediaScope.InFolder(folder.id)) },
        supportingContent = { Text(countText(summary.itemCount)) },
        leadingContent = { Icon(painterResource(VaultIcons.Folder), contentDescription = null) },
        trailingContent = {
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.testTag(FoldersTags.menu(folder.id))) {
                    Icon(
                        painterResource(VaultIcons.MoreVert),
                        contentDescription = stringResource(R.string.folders_row_menu),
                    )
                }
                FolderMenu(
                    expanded = menu,
                    onDismiss = { menu = false },
                    onRename = { onRename(folder) },
                    onDelete = { onDelete(folder) },
                )
            }
        },
        modifier = Modifier.testTag(FoldersTags.folder(folder.id)),
    ) { Text(folder.name.value, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

/** Rename/delete menu, shared by the folder rows and the open folder's top bar. */
@Composable
fun FolderMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, properties = securePopup) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.folders_rename)) },
            onClick = {
                onDismiss()
                onRename()
            },
            modifier = Modifier.testTag(FoldersTags.RENAME),
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.folders_delete)) },
            onClick = {
                onDismiss()
                onDelete()
            },
            modifier = Modifier.testTag(FoldersTags.DELETE),
        )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.footer(folders: LazyPagingItems<FolderSummary>) {
    val refresh = folders.loadState.refresh
    val append = folders.loadState.append
    when {
        refresh is LoadState.Error || append is LoadState.Error -> {
            item(key = "error") {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp).testTag(FoldersTags.LOAD_ERROR),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(R.string.folders_load_error),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                    TextButton(onClick = folders::retry) { Text(stringResource(R.string.action_retry)) }
                }
            }
        }

        refresh is LoadState.Loading || append is LoadState.Loading -> {
            item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                }
            }
        }

        folders.itemCount == 0 && append.endOfPaginationReached -> {
            item(key = "empty") {
                Column(Modifier.fillMaxWidth().padding(24.dp).testTag(FoldersTags.EMPTY_HINT)) {
                    Text(stringResource(R.string.folders_empty_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.folders_empty_message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private val FAB_CLEARANCE = 88.dp
