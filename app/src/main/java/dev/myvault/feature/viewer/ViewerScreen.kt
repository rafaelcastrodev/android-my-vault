package dev.myvault.feature.viewer

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.myvault.R
import dev.myvault.app.vaultContainer
import dev.myvault.core.designsystem.component.ErrorState
import dev.myvault.core.designsystem.component.LoadingState
import dev.myvault.data.viewer.PhotoRef
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.SortOrder
import dev.myvault.feature.deletion.DeleteMediaHost
import dev.myvault.feature.deletion.DeleteMediaViewModel
import dev.myvault.feature.deletion.deleteMessageText
import dev.myvault.feature.export.ExportConfirmationHost
import dev.myvault.feature.export.ExportMediaViewModel
import dev.myvault.feature.export.MediaAction
import dev.myvault.feature.export.MediaActionsMenu
import dev.myvault.feature.folders.MoveToFolderHost
import dev.myvault.feature.folders.MoveToFolderViewModel
import kotlinx.coroutines.launch
import kotlin.math.abs

object ViewerTags {
    const val SCREEN = "viewer_screen"
    const val IMAGE = "viewer_image"
    const val PREVIOUS = "viewer_previous"
    const val NEXT = "viewer_next"
    const val CLOSE = "viewer_close"
    const val MENU = "viewer_menu"
    const val MOVE = "viewer_move"
    const val DELETE = "viewer_delete"
    const val EXPORT = "viewer_export"
}

/**
 * [scope] is the listing the photo was opened from: previous/next stay inside
 * it (ADR 0017, D4). "Mover" opens the folder sheet for the current photo,
 * which stays on screen after the move. "Excluir" asks and deletes it
 * permanently (ADR 0018, D3): the next photo of the scope follows, else the
 * previous one, else the viewer closes and the grid shows the result.
 * "Exportar" copies it to the device's gallery (ADR 0021); if it was removed
 * from the vault afterwards, the viewer moves on in the same way.
 */
@Composable
fun ViewerRoute(
    initial: PhotoRef,
    order: SortOrder,
    scope: MediaScope,
    onClose: () -> Unit,
    onLock: () -> Unit,
) {
    val model: ViewerViewModel<Bitmap> =
        viewModel(
            factory =
                viewModelFactory {
                    initializer { ViewerViewModel(vaultContainer().photos, initial, order, scope) }
                },
        )
    val moveModel: MoveToFolderViewModel = viewModel(factory = MoveToFolderViewModel.Factory)
    val deleteModel: DeleteMediaViewModel = viewModel(factory = DeleteMediaViewModel.Factory)
    val exportModel: ExportMediaViewModel = viewModel(factory = ExportMediaViewModel.Factory)
    val removed by exportModel.removedIds.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val state by model.state.collectAsState()
    val deleting by deleteModel.deletion.busy.collectAsState()
    val outcome by deleteModel.deletion.outcome.collectAsState()
    val outcomeText = deleteMessageText(outcome?.message)
    val routeScope = rememberCoroutineScope()
    LaunchedEffect(outcome) {
        val current = outcome ?: return@LaunchedEffect
        // Off this effect: consuming the outcome restarts it.
        routeScope.launch {
            if (current.deleted && !model.showAfterDeletion()) {
                deleteModel.notices.post(current.message)
                model.close()
                onClose()
            } else if (outcomeText != null) {
                snackbar.showSnackbar(outcomeText)
            }
        }
        deleteModel.deletion.consumeOutcome()
    }
    LaunchedEffect(removed) {
        val current =
            model.state.value.ref
                ?.id
        if (current == null || current !in removed) return@LaunchedEffect
        // Off this effect: dismissing the result restarts it.
        routeScope.launch {
            if (!model.showAfterDeletion()) {
                model.close()
                onClose()
            }
        }
    }
    BackHandler {
        model.close()
        onClose()
    }
    LaunchedEffect(state.request, state.loading) {
        if (state.loading) {
            // Commit a frame without the previous image before starting the next decode.
            withFrameNanos { }
            model.load(state.request)
        }
    }
    Box(Modifier.fillMaxSize()) {
        ViewerScreen(
            state,
            model::previous,
            model::next,
            model::retry,
            {
                model.close()
                onClose()
            },
            {
                model.close()
                onLock()
            },
            onMove = { state.ref?.id?.let { moveModel.mover.open(setOf(it)) } },
            onDelete = { state.ref?.id?.let { deleteModel.deletion.request(setOf(it)) } },
            deleting = deleting,
            onExport = { state.ref?.id?.let { exportModel.export.request(setOf(it)) } },
        )
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).safeDrawingPadding())
    }
    MoveToFolderHost(moveModel.mover, snackbar)
    DeleteMediaHost(deleteModel.deletion, snackbar, showOutcome = false)
    ExportConfirmationHost(exportModel.export)
}

@Composable
fun ViewerScreen(
    state: ViewerState<Bitmap>,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    onLock: () -> Unit,
    onMove: () -> Unit = {},
    onDelete: () -> Unit = {},
    deleting: Boolean = false,
    onExport: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .testTag(ViewerTags.SCREEN),
    ) {
        Row(Modifier.fillMaxWidth()) {
            TextButton(onClick = onClose, modifier = Modifier.testTag(ViewerTags.CLOSE)) {
                Text(stringResource(R.string.viewer_close))
            }
            Box(Modifier.weight(1f))
            TextButton(onClick = onLock) { Text(stringResource(R.string.action_lock)) }
            MediaActionsMenu(
                expanded = menu,
                onExpandedChange = { menu = it },
                actions =
                    listOf(
                        MediaAction(stringResource(R.string.move_to_folder), ViewerTags.MOVE, onClick = onMove),
                        MediaAction(stringResource(R.string.export_action), ViewerTags.EXPORT, onClick = onExport),
                        MediaAction(
                            label = stringResource(R.string.delete_media_action),
                            tag = ViewerTags.DELETE,
                            enabled = !deleting,
                            onClick = onDelete,
                        ),
                    ),
                enabled = state.ref != null,
                modifier = Modifier.testTag(ViewerTags.MENU),
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val image = state.image
            when {
                state.loading -> LoadingState()
                state.failed -> ErrorState(stringResource(R.string.viewer_error), onRetry)
                image != null -> key(state.request) { ZoomablePhoto(image, onPrevious, onNext) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            TextButton(
                onClick = onPrevious,
                enabled = state.neighbors.previous != null,
                modifier = Modifier.testTag(ViewerTags.PREVIOUS),
            ) { Text(stringResource(R.string.viewer_previous)) }
            Box(Modifier.weight(1f))
            TextButton(
                onClick = onNext,
                enabled = state.neighbors.next != null,
                modifier = Modifier.testTag(ViewerTags.NEXT),
            ) { Text(stringResource(R.string.viewer_next)) }
        }
    }
}

@Composable
private fun ZoomablePhoto(
    bitmap: Bitmap,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    var transform by remember { mutableStateOf(ViewerTransform()) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val resetLabel = stringResource(R.string.viewer_reset_zoom)
    val zoomLabel = stringResource(R.string.viewer_zoom_in)
    val zoomState = stringResource(R.string.viewer_zoom_level, (transform.scale * 100).toInt())
    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged {
                viewport = it
                transform = ViewerTransform()
            }.testTag(ViewerTags.IMAGE)
            .semantics {
                stateDescription = zoomState
                customActions =
                    listOf(
                        CustomAccessibilityAction(resetLabel) {
                            transform = ViewerTransform()
                            true
                        },
                        CustomAccessibilityAction(zoomLabel) {
                            transform =
                                transform.update(
                                    2f,
                                    0f,
                                    0f,
                                    0f,
                                    0f,
                                    viewport.width.toFloat(),
                                    viewport.height.toFloat(),
                                    bitmap.width,
                                    bitmap.height,
                                )
                            true
                        },
                    )
            }.pointerInput(bitmap, viewport) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    val swipe = ViewerSwipe(64.dp.toPx(), transform.scale > 1f)
                    var motion = 0f
                    var pinching = false
                    var cancelled = false
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.any { it.isConsumed }) {
                            cancelled = true
                            break
                        }
                        if (event.changes.none { it.pressed }) break
                        val pan = event.calculatePan()
                        val zoom = event.calculateZoom()
                        val multi = event.changes.count { it.pressed } > 1
                        pinching = pinching || multi
                        swipe.add(pan.x, pan.y, multi)
                        motion += abs(pan.x) + abs(pan.y)
                        if (motion > viewConfiguration.touchSlop || pinching) {
                            val centroid = event.calculateCentroid(useCurrent = false)
                            transform =
                                transform.update(
                                    zoom,
                                    pan.x,
                                    pan.y,
                                    centroid.x - size.width / 2f,
                                    centroid.y - size.height / 2f,
                                    size.width.toFloat(),
                                    size.height.toFloat(),
                                    bitmap.width,
                                    bitmap.height,
                                )
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                    if (!cancelled) {
                        when (swipe.direction()) {
                            -1 -> onPrevious()
                            1 -> onNext()
                        }
                    }
                }
            },
    ) {
        Image(
            bitmap = image,
            contentDescription = stringResource(R.string.viewer_photo),
            contentScale = ContentScale.Fit,
            modifier =
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = transform.scale
                    scaleY = transform.scale
                    translationX = transform.x
                    translationY = transform.y
                },
        )
    }
}
