package dev.myvault.feature.gallery

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.IntentSender
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
import dev.myvault.domain.model.SortOrder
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

    /** One tile; the id is a random UUID (no name, path or content). */
    fun media(id: String): String = "gallery_media_$id"
}

@Composable
fun GalleryRoute(
    onLock: () -> Unit,
    imageLoader: ImageLoader,
    onOpenPhoto: (PhotoRef, SortOrder) -> Unit = { _, _ -> },
    onOpenVideo: (VideoRef) -> Unit = {},
    viewModel: GalleryViewModel = viewModel(factory = GalleryViewModel.Factory),
    importViewModel: ImportViewModel<IntentSender> = viewModel(factory = ImportViewModel.Factory),
) {
    val entries = viewModel.entries.collectAsLazyPagingItems()
    val order by viewModel.order.collectAsState()
    val importState by importViewModel.uiState.collectAsState()
    val deleteRequest by importViewModel.deleteRequest.collectAsState()
    // Photo Picker, one item (ADR 0011): no storage permission; the result is a URI with a temporary grant.
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            importViewModel.onPicked(uri?.toString())
        }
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
        onOpenPhoto = { onOpenPhoto(PhotoRef(it.id, it.date), order) },
        onOpenVideo = { onOpenVideo(VideoRef(it.id)) },
        onImport = {
            if (importViewModel.onPickRequested()) {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
        },
        importEnabled = !importState.isRunning,
    )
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
 * "Todas as mídias" (spec 9.2, ADR 0014): photos and videos together in a
 * paged grid, with a full-width header per month. Photos open the M10 viewer;
 * videos open the M11 player.
 */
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
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            VaultTopBar(
                title = stringResource(R.string.gallery_title),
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
                },
            )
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
                    GalleryGrid(entries, imageLoader, zone, contentModifier, onOpenPhoto, onOpenVideo)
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
                    title = stringResource(R.string.gallery_empty_title),
                    message = stringResource(R.string.gallery_empty_message),
                    modifier = contentModifier,
                )
            }

            else -> {
                LoadingState(modifier = contentModifier)
            }
        }
    }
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
                    MediaTile(entry.media, imageLoader, zone, onOpenPhoto, onOpenVideo)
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
 */
@Composable
private fun MediaTile(
    media: GalleryMedia,
    imageLoader: ImageLoader,
    zone: ZoneId,
    onOpenPhoto: (GalleryMedia) -> Unit,
    onOpenVideo: (GalleryMedia) -> Unit,
) {
    val description = describe(media, zone)
    Box(
        modifier =
            Modifier
                .aspectRatio(1f)
                .clickable { if (media.kind == MediaKind.IMAGE) onOpenPhoto(media) else onOpenVideo(media) }
                .semantics(mergeDescendants = true) { contentDescription = description }
                .testTag(GalleryTags.media(media.id)),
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
