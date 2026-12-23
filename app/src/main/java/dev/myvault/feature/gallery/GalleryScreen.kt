package dev.myvault.feature.gallery

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.IntentSender
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import coil3.ImageLoader
import dev.myvault.R
import dev.myvault.core.designsystem.component.EmptyState
import dev.myvault.core.designsystem.component.ErrorState
import dev.myvault.core.designsystem.component.LoadingState
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.component.VaultThumbnail
import dev.myvault.core.designsystem.component.VaultTopBar
import dev.myvault.core.designsystem.component.VaultTopBarAction
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.data.video.VideoRef
import dev.myvault.data.viewer.PhotoRef
import dev.myvault.domain.model.GalleryMedia
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.SortOrder
import dev.myvault.feature.deletion.DeleteMediaHost
import dev.myvault.feature.deletion.DeletionNoticesHost
import dev.myvault.feature.export.ExportConfirmationHost
import dev.myvault.feature.export.MediaAction
import dev.myvault.feature.export.MediaActionsMenu
import dev.myvault.feature.folders.MoveToFolderHost
import dev.myvault.feature.mediaimport.ImportDialogs
import dev.myvault.feature.mediaimport.ImportViewModel
import kotlinx.coroutines.flow.flowOf
import java.time.ZoneId

object GalleryTags {
    const val IMPORT = "gallery_import"
    const val ORDER = "gallery_order"
    const val GRID = "gallery_grid"
    const val MONTH_HEADER = "gallery_month_header"
    const val VIDEO_BADGE = "gallery_video_badge"
    const val BROKEN = "gallery_media_broken"
    const val APPEND_LOADING = "gallery_append_loading"
    const val APPEND_ERROR = "gallery_append_error"
    const val SELECTION_CANCEL = "gallery_selection_cancel"
    const val SELECTION_MOVE = "gallery_selection_move"
    const val SELECTION_DELETE = "gallery_selection_delete"
    const val SELECTION_MENU = "gallery_selection_menu"
    const val SELECTION_EXPORT = "gallery_selection_export"
    const val SELECTION_TITLE = "gallery_selection_title"
    const val SELECTED_MARK = "gallery_selected_mark"

    /** One tile; the id is a random UUID (no name, path or content). */
    fun media(id: String): String = "gallery_media_$id"
}

@Composable
fun GalleryRoute(
    onLock: () -> Unit,
    imageLoader: ImageLoader,
    onOpenPhoto: (PhotoRef, SortOrder, MediaScope) -> Unit = { _, _, _ -> },
    onOpenVideo: (VideoRef) -> Unit = {},
    viewModel: GalleryViewModel = viewModel(factory = GalleryViewModel.Factory),
    importViewModel: ImportViewModel<IntentSender> = viewModel(factory = ImportViewModel.Factory),
) {
    val entries = viewModel.entries.collectAsLazyPagingItems()
    val order by viewModel.order.collectAsState()
    val selection by viewModel.selection.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val importState by importViewModel.uiState.collectAsState()
    val deleteRequest by importViewModel.deleteRequest.collectAsState()
    // Photo Picker, one or more items up to the system limit (ADR 0011; ADR 0020, D1): no storage
    // permission; each result is a URI with a temporary grant, in selection order.
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
            importViewModel.onPicked(uris.map { it.toString() })
        }
    KeepScreenOnWhile(importState.isRunning)
    // System delete dialog (ADR 0012, D2/D3). It is translucent: the activity only pauses, so the vault
    // stays unlocked while it is shown. A failed launch comes back as RESULT_CANCELED with an extra.
    val deleteDialog =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val notShown =
                result.data?.hasExtra(ActivityResultContracts.StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION) ==
                    true
            importViewModel.onDeleteAnswer(if (notShown) null else result.resultCode == Activity.RESULT_OK)
        }
    LaunchedEffect(deleteRequest) {
        val sender = deleteRequest ?: return@LaunchedEffect
        importViewModel.onDeleteRequestLaunched()
        try {
            deleteDialog.launch(IntentSenderRequest.Builder(sender).build())
        } catch (_: ActivityNotFoundException) {
            importViewModel.onDeleteAnswer(null)
        }
    }
    GalleryScreen(
        entries = entries,
        order = order,
        imageLoader = imageLoader,
        onLock = onLock,
        onToggleOrder = viewModel::toggleOrder,
        onOpenPhoto = { onOpenPhoto(PhotoRef(it.id, it.date), order, MediaScope.All) },
        onOpenVideo = { onOpenVideo(VideoRef(it.id)) },
        onImport = {
            if (importViewModel.onPickRequested()) {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
        },
        importEnabled = !importState.isRunning && selection.isEmpty(),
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
    )
    MoveToFolderHost(viewModel.mover, snackbar)
    DeleteMediaHost(viewModel.deletion, snackbar)
    ExportConfirmationHost(viewModel.export)
    DeletionNoticesHost(viewModel.notices, snackbar)
    ImportDialogs(
        state = importState,
        imageLoader = imageLoader,
        onCancel = importViewModel::cancel,
        onDismissResult = importViewModel::dismissResult,
        onDeleteOriginal = importViewModel::deleteOriginal,
        onKeepOriginal = importViewModel::keepOriginal,
    )
}

/**
 * `keepScreenOn` on the window's view while an import runs (ADR 0020, D1): turning the screen off
 * locks the vault and cancels the batch. Never a wake lock; cleared when the import ends or the
 * screen leaves.
 */
@Composable
private fun KeepScreenOnWhile(active: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, active) {
        view.keepScreenOn = active
        onDispose { view.keepScreenOn = false }
    }
}

/**
 * Multi-selection of the grid (ADR 0017, D3): long press starts it, a tap
 * toggles while it is active, back or cancel leaves it; [onMove] opens the
 * folder sheet, [onDelete] the deletion confirmation (ADR 0018, D3) and
 * [onExport] the export confirmation (ADR 0021).
 * The ids are held by the ViewModel, in memory only.
 */
class GallerySelection(
    val selected: Set<String>,
    val onStart: (String) -> Unit,
    val onToggle: (String) -> Unit,
    val onClear: () -> Unit,
    val onMove: () -> Unit,
    val onDelete: () -> Unit = {},
    val onExport: () -> Unit = {},
) {
    val active: Boolean get() = selected.isNotEmpty()

    override fun toString(): String = "GallerySelection(count=${selected.size})"

    companion object {
        val NONE = GallerySelection(emptySet(), {}, {}, {}, {})
    }
}

/**
 * "Todas as mídias" (spec 9.2, ADR 0014): photos and videos together in a
 * paged grid, with a full-width header per month. Photos open the M10 viewer;
 * videos open the M11 player. The same screen shows a folder or "Sem pasta"
 * (ADR 0017, D1) with its own [title], a back [navigationIcon] and the
 * folder's [menu]; there the import FAB is disabled.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryScreen(
    entries: LazyPagingItems<GalleryEntry>,
    order: SortOrder,
    imageLoader: ImageLoader,
    onLock: () -> Unit,
    onToggleOrder: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
    importEnabled: Boolean = true,
    zone: ZoneId = ZoneId.systemDefault(),
    onOpenPhoto: (GalleryMedia) -> Unit = {},
    onOpenVideo: (GalleryMedia) -> Unit = {},
    title: String = stringResource(R.string.gallery_title),
    navigationIcon: @Composable () -> Unit = {},
    menu: @Composable RowScope.() -> Unit = {},
    selection: GallerySelection = GallerySelection.NONE,
    snackbar: SnackbarHostState? = null,
    emptyTitle: String = stringResource(R.string.gallery_empty_title),
    emptyMessage: String = stringResource(R.string.gallery_empty_message),
) {
    BackHandler(enabled = selection.active, onBack = selection.onClear)
    Scaffold(
        modifier = modifier,
        snackbarHost = { snackbar?.let { SnackbarHost(it) } },
        topBar = {
            if (selection.active) {
                SelectionTopBar(selection)
            } else {
                VaultTopBar(
                    title = title,
                    navigationIcon = navigationIcon,
                    actions = {
                        VaultTopBarAction(
                            icon = VaultIcons.SwapVertical,
                            contentDescription =
                                stringResource(
                                    when (order) {
                                        SortOrder.NEWEST_FIRST -> R.string.gallery_order_show_oldest
                                        SortOrder.OLDEST_FIRST -> R.string.gallery_order_show_newest
                                    },
                                ),
                            onClick = onToggleOrder,
                            modifier = Modifier.testTag(GalleryTags.ORDER),
                        )
                        VaultTopBarAction(
                            icon = VaultIcons.Lock,
                            contentDescription = stringResource(R.string.action_lock),
                            onClick = onLock,
                        )
                        menu()
                    },
                )
            }
        },
        floatingActionButton = {
            if (importEnabled) {
                ExtendedFloatingActionButton(
                    onClick = onImport,
                    icon = { Icon(painter = painterResource(VaultIcons.Add), contentDescription = null) },
                    text = { Text(text = stringResource(R.string.gallery_import)) },
                    modifier = Modifier.testTag(GalleryTags.IMPORT),
                )
            }
        },
    ) { padding ->
        val contentModifier = Modifier.padding(padding)
        val refresh = entries.loadState.refresh
        when {
            entries.itemCount > 0 -> {
                // A fresh scroll state per order: after a toggle the list starts at its top.
                key(order) {
                    GalleryGrid(entries, imageLoader, zone, contentModifier, onOpenPhoto, onOpenVideo, selection)
                }
            }

            refresh is LoadState.Error -> {
                ErrorState(
                    message = stringResource(R.string.status_error_message),
                    onRetry = entries::retry,
                    modifier = contentModifier,
                )
            }

            refresh is LoadState.NotLoading && entries.loadState.append.endOfPaginationReached -> {
                EmptyState(
                    icon = VaultIcons.Gallery,
                    title = emptyTitle,
                    message = emptyMessage,
                    modifier = contentModifier,
                )
            }

            else -> {
                LoadingState(modifier = contentModifier)
            }
        }
    }
}

/**
 * Replaces the top bar while selecting: cancel, count, "Mover" (ADR 0017, D3), "Excluir"
 * (ADR 0018, D3) and a menu with "Exportar" (ADR 0021).
 */
@Composable
private fun SelectionTopBar(selection: GallerySelection) {
    var menu by remember { mutableStateOf(false) }
    val count = selection.selected.size
    VaultTopBar(
        title = pluralStringResource(R.plurals.selection_count, count, count),
        modifier = Modifier.testTag(GalleryTags.SELECTION_TITLE),
        navigationIcon = {
            IconButton(onClick = selection.onClear, modifier = Modifier.testTag(GalleryTags.SELECTION_CANCEL)) {
                Icon(
                    painter = painterResource(VaultIcons.Close),
                    contentDescription = stringResource(R.string.selection_cancel),
                )
            }
        },
        actions = {
            TextButton(onClick = selection.onMove, modifier = Modifier.testTag(GalleryTags.SELECTION_MOVE)) {
                Text(stringResource(R.string.selection_move))
            }
            TextButton(onClick = selection.onDelete, modifier = Modifier.testTag(GalleryTags.SELECTION_DELETE)) {
                Text(stringResource(R.string.selection_delete))
            }
            MediaActionsMenu(
                expanded = menu,
                onExpandedChange = { menu = it },
                actions =
                    listOf(
                        MediaAction(
                            label = stringResource(R.string.export_action),
                            tag = GalleryTags.SELECTION_EXPORT,
                            onClick = selection.onExport,
                        ),
                    ),
                modifier = Modifier.testTag(GalleryTags.SELECTION_MENU),
            )
        },
    )
}

private const val CONTENT_HEADER = "header"
private const val CONTENT_MEDIA = "media"
private const val CONTENT_FOOTER = "footer"

@Composable
private fun GalleryGrid(
    entries: LazyPagingItems<GalleryEntry>,
    imageLoader: ImageLoader,
    zone: ZoneId,
    modifier: Modifier = Modifier,
    onOpenPhoto: (GalleryMedia) -> Unit,
    onOpenVideo: (GalleryMedia) -> Unit,
    selection: GallerySelection,
) {
    val spacing = VaultTheme.spacing
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = TILE_MIN_SIZE),
        state = rememberLazyGridState(),
        // Room under the FAB for the last row.
        contentPadding = PaddingValues(bottom = FAB_CLEARANCE),
        horizontalArrangement = Arrangement.spacedBy(TILE_GAP),
        verticalArrangement = Arrangement.spacedBy(TILE_GAP),
        modifier = modifier.fillMaxSize().testTag(GalleryTags.GRID),
    ) {
        items(
            count = entries.itemCount,
            key = entries.itemKey { it.key },
            contentType =
                entries.itemContentType {
                    if (it is GalleryEntry.MonthHeader) CONTENT_HEADER else CONTENT_MEDIA
                },
            span = { index ->
                if (entries.peek(index) is GalleryEntry.MonthHeader) GridItemSpan(maxLineSpan) else GridItemSpan(1)
            },
        ) { index ->
            when (val entry = entries[index]) {
                is GalleryEntry.MonthHeader -> {
                    Text(
                        text = GalleryFormat.month(entry.month),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = spacing.medium, vertical = spacing.small)
                                .semantics { heading() }
                                .testTag(GalleryTags.MONTH_HEADER),
                    )
                }

                is GalleryEntry.Media -> {
                    MediaTile(entry.media, imageLoader, zone, onOpenPhoto, onOpenVideo, selection)
                }

                // Placeholders are disabled (D3); a slot is never empty.
                null -> {
                    Box(Modifier.aspectRatio(1f))
                }
            }
        }
        appendFooter(entries)
    }
}

private fun LazyGridScope.appendFooter(entries: LazyPagingItems<GalleryEntry>) {
    when (entries.loadState.append) {
        is LoadState.Loading -> {
            item(key = "append_loading", span = { GridItemSpan(maxLineSpan) }, contentType = CONTENT_FOOTER) {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp).testTag(GalleryTags.APPEND_LOADING))
                }
            }
        }

        is LoadState.Error -> {
            item(key = "append_error", span = { GridItemSpan(maxLineSpan) }, contentType = CONTENT_FOOTER) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp).testTag(GalleryTags.APPEND_ERROR),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.gallery_load_more_error),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                    TextButton(onClick = entries::retry) { Text(stringResource(R.string.action_retry)) }
                }
            }
        }

        is LoadState.NotLoading -> {}
    }
}

/** Accessible description of a tile: kind, duration and full date (D6). */
@Composable
private fun describe(
    media: GalleryMedia,
    zone: ZoneId,
): String {
    val date = GalleryFormat.fullDate(media.date, zone)
    val duration = GalleryFormat.duration(media.durationMs)
    return when {
        media.isBroken && media.kind == MediaKind.VIDEO -> stringResource(R.string.gallery_media_video_broken, date)
        media.isBroken -> stringResource(R.string.gallery_media_photo_broken, date)
        media.kind == MediaKind.IMAGE -> stringResource(R.string.gallery_media_photo, date)
        duration != null -> stringResource(R.string.gallery_media_video, duration, date)
        else -> stringResource(R.string.gallery_media_video_no_duration, date)
    }
}

/**
 * Square tile. A broken item (status ERROR: no readable content) shows the
 * error icon without asking the loader, since rebuilding its thumbnail would
 * need the missing content. Videos carry a play badge with the duration.
 * Long press selects (ADR 0017, D3); while selecting, a tap toggles and the
 * tile shows whether it is selected.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaTile(
    media: GalleryMedia,
    imageLoader: ImageLoader,
    zone: ZoneId,
    onOpenPhoto: (GalleryMedia) -> Unit,
    onOpenVideo: (GalleryMedia) -> Unit,
    selection: GallerySelection,
) {
    val description = describe(media, zone)
    val selecting = selection.active
    val isSelected = media.id in selection.selected
    val selectedLabel = stringResource(if (isSelected) R.string.selection_selected else R.string.selection_not_selected)
    val selectLabel = stringResource(R.string.selection_select_action)
    Box(
        modifier =
            Modifier
                .aspectRatio(1f)
                .combinedClickable(
                    onLongClick = { selection.onStart(media.id) },
                    onLongClickLabel = selectLabel,
                    onClick = {
                        when {
                            selecting -> selection.onToggle(media.id)
                            media.kind == MediaKind.IMAGE -> onOpenPhoto(media)
                            else -> onOpenVideo(media)
                        }
                    },
                ).semantics(mergeDescendants = true) {
                    contentDescription = description
                    if (selecting) {
                        selected = isSelected
                        stateDescription = selectedLabel
                    }
                }.testTag(GalleryTags.media(media.id)),
    ) {
        if (media.isBroken) {
            Box(
                modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(VaultIcons.Error),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp).testTag(GalleryTags.BROKEN),
                )
            }
        } else {
            VaultThumbnail(
                model = media.thumbnail,
                imageLoader = imageLoader,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (media.kind == MediaKind.VIDEO) {
            VideoBadge(
                duration = GalleryFormat.duration(media.durationMs),
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp),
            )
        }
        if (selecting) SelectionMark(isSelected)
    }
}

@Composable
private fun SelectionMark(selected: Boolean) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .then(if (selected) Modifier.background(SELECTED_SCRIM) else Modifier),
    ) {
        Icon(
            painter = painterResource(if (selected) VaultIcons.CheckCircleFilled else VaultIcons.RadioUnchecked),
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else Color.White,
            modifier =
                Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .size(24.dp)
                    .then(if (selected) Modifier.testTag(GalleryTags.SELECTED_MARK) else Modifier),
        )
    }
}

@Composable
private fun VideoBadge(
    duration: String?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
            modifier
                .background(BADGE_SCRIM, RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp)
                .testTag(GalleryTags.VIDEO_BADGE)
                // The tile's description already says "Vídeo" and the duration.
                .clearAndSetSemantics {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            painter = painterResource(VaultIcons.PlayFilled),
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(14.dp),
        )
        if (duration != null) {
            Text(text = duration, style = MaterialTheme.typography.labelSmall, color = Color.White)
        }
    }
}

private val TILE_MIN_SIZE = 96.dp
private val TILE_GAP = 2.dp
private val FAB_CLEARANCE = 88.dp
private val BADGE_SCRIM = Color.Black.copy(alpha = 0.6f)
private val SELECTED_SCRIM = Color.Black.copy(alpha = 0.35f)

@Preview
@Composable
private fun GalleryEmptyPreview() {
    VaultTheme {
        val entries = flowOf(PagingData.empty<GalleryEntry>()).collectAsLazyPagingItems()
        GalleryScreen(
            entries = entries,
            order = SortOrder.NEWEST_FIRST,
            imageLoader = ImageLoader(LocalContext.current),
            onLock = {},
            onToggleOrder = {},
            onImport = {},
        )
    }
}
