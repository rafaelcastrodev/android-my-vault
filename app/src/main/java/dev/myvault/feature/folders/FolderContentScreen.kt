package dev.myvault.feature.folders

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.compose.collectAsLazyPagingItems
import coil3.ImageLoader
import dev.myvault.R
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.data.video.VideoRef
import dev.myvault.data.viewer.PhotoRef
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.SortOrder
import dev.myvault.feature.deletion.DeleteMediaHost
import dev.myvault.feature.deletion.DeletionNoticesHost
import dev.myvault.feature.export.ExportConfirmationHost
import dev.myvault.feature.gallery.GalleryScreen
import dev.myvault.feature.gallery.GallerySelection
import dev.myvault.feature.gallery.GalleryViewModel
import dev.myvault.feature.gallery.ScopeHeader

object FolderContentTags {
    const val BACK = "folder_content_back"
    const val MENU = "folder_content_menu"
}

/**
 * One folder or "Sem pasta" (ADR 0017, D1): the gallery grid with its own
 * scope, the shared order and month headers; the title has the name and the
 * count. A folder also offers rename and delete; once it no longer exists
 * (deleted here) the route closes. The ViewModel key carries only the
 * route's opening counter, so a reopened route never reuses another
 * folder's ViewModel; nothing here enters saved state.
 */
@Composable
fun FolderContentRoute(
    scope: MediaScope,
    token: Long,
    imageLoader: ImageLoader,
    onBack: () -> Unit,
    onClosed: () -> Unit,
    onLock: () -> Unit,
    onOpenPhoto: (PhotoRef, SortOrder, MediaScope) -> Unit,
    onOpenVideo: (VideoRef) -> Unit,
) {
    val viewModel: GalleryViewModel = viewModel(key = "folder-$token", factory = GalleryViewModel.factory(scope))
    val entries = viewModel.entries.collectAsLazyPagingItems()
    val order by viewModel.order.collectAsState()
    val selection by viewModel.selection.collectAsState()
    val header by viewModel.header.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(header.gone) { if (header.gone) onClosed() }
    GalleryScreen(
        entries = entries,
        order = order,
        imageLoader = imageLoader,
        onLock = onLock,
        onToggleOrder = viewModel::toggleOrder,
        onImport = {},
        importEnabled = false,
        onOpenPhoto = { onOpenPhoto(PhotoRef(it.id, it.date), order, scope) },
        onOpenVideo = { onOpenVideo(VideoRef(it.id)) },
        title = title(scope, header),
        navigationIcon = {
            IconButton(onClick = onBack, modifier = Modifier.testTag(FolderContentTags.BACK)) {
                Icon(painterResource(VaultIcons.ArrowBack), contentDescription = stringResource(R.string.folders_back))
            }
        },
        menu = {
            val folder = header.folder
            if (folder != null) {
                var open by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { open = true }, modifier = Modifier.testTag(FolderContentTags.MENU)) {
                        Icon(
                            painterResource(VaultIcons.MoreVert),
                            contentDescription = stringResource(R.string.folders_menu),
                        )
                    }
                    FolderMenu(
                        expanded = open,
                        onDismiss = { open = false },
                        onRename = { viewModel.editor.startRename(folder) },
                        onDelete = { viewModel.editor.requestDelete(folder.id) },
                    )
                }
            }
        },
        selection =
            GallerySelection(
                selected = selection,
                onStart = viewModel::startSelection,
                onToggle = viewModel::toggle,
                onClear = viewModel::clearSelection,
                onMove = viewModel::moveSelection,
                onDelete = viewModel::deleteSelection,
                onExport = viewModel::exportSelection,
            ),
        snackbar = snackbar,
        emptyTitle = stringResource(R.string.folder_empty_title),
        emptyMessage = stringResource(R.string.folder_empty_message),
    )
    FolderEditorDialogs(viewModel.editor, snackbar)
    MoveToFolderHost(viewModel.mover, snackbar)
    DeleteMediaHost(viewModel.deletion, snackbar)
    ExportConfirmationHost(viewModel.export)
    DeletionNoticesHost(viewModel.notices, snackbar)
}

@Composable
private fun title(
    scope: MediaScope,
    header: ScopeHeader,
): String {
    val name =
        if (scope == MediaScope.Unfiled) {
            stringResource(R.string.folders_unfiled)
        } else {
            header.folder?.name?.value ?: ""
        }
    val count = header.count
    return if (count == null) name else stringResource(R.string.folder_title_with_count, name, count)
}
