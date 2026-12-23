package dev.myvault.feature.video

import android.media.AudioManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.Player
import dev.myvault.R
import dev.myvault.app.vaultContainer
import dev.myvault.core.designsystem.component.EmptyState
import dev.myvault.core.designsystem.component.ErrorState
import dev.myvault.core.designsystem.component.LoadingState
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.data.video.VideoFailure
import dev.myvault.data.video.VideoRef
import dev.myvault.feature.deletion.DeleteMediaHost
import dev.myvault.feature.deletion.DeleteMediaViewModel
import dev.myvault.feature.deletion.deleteMessageText
import dev.myvault.feature.export.ExportConfirmationHost
import dev.myvault.feature.export.ExportMediaViewModel
import dev.myvault.feature.export.MediaAction
import dev.myvault.feature.export.MediaActionsMenu
import dev.myvault.feature.folders.MoveToFolderHost
import dev.myvault.feature.folders.MoveToFolderViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object PlayerTags {
    const val SCREEN = "player_screen"
    const val SURFACE = "player_surface"
    const val CLOSE = "player_close"
    const val LOCK = "player_lock"
    const val MENU = "player_menu"
    const val MOVE = "player_move"
    const val DELETE = "player_delete"
    const val EXPORT = "player_export"
    const val PLAY_PAUSE = "player_play_pause"
    const val MUTE = "player_mute"
    const val FULLSCREEN = "player_fullscreen"
    const val SEEK = "player_seek"
    const val POSITION = "player_position"
    const val DURATION = "player_duration"
    const val BUFFERING = "player_buffering"
    const val UNSUPPORTED = "player_unsupported"
    const val UNREADABLE = "player_unreadable"
}

/**
 * One video, in memory only (ADR 0016, D4). The player lives in the
 * entry's [PlayerViewModel]; back, close and lock release it before the
 * navigation fade. While shown, the volume keys drive the media stream and
 * the screen stays on during playback (no wake lock). "Excluir" pauses,
 * asks and deletes the video permanently (ADR 0018, D3); once deleted the
 * player is released, the route closes and the grid shows the result.
 * "Exportar" also pauses (ADR 0021); if the video was removed from the
 * vault afterwards, the route closes.
 */
@Composable
fun PlayerRoute(
    video: VideoRef,
    onClose: () -> Unit,
    onLock: () -> Unit,
) {
    val model: PlayerViewModel<Player> =
        viewModel(
            factory =
                viewModelFactory {
                    initializer { PlayerViewModel(vaultContainer().videos, video) }
                },
        )
    val moveModel: MoveToFolderViewModel = viewModel(factory = MoveToFolderViewModel.Factory)
    val deleteModel: DeleteMediaViewModel = viewModel(factory = DeleteMediaViewModel.Factory)
    val exportModel: ExportMediaViewModel = viewModel(factory = ExportMediaViewModel.Factory)
    val removedIds by exportModel.removedIds.collectAsState()
    val removed = video.id in removedIds
    val snackbar = remember { SnackbarHostState() }
    val state by model.state.collectAsState()
    val deleting by deleteModel.deletion.busy.collectAsState()
    val outcome by deleteModel.deletion.outcome.collectAsState()
    val outcomeText = deleteMessageText(outcome?.message)
    val routeScope = rememberCoroutineScope()
    LaunchedEffect(outcome) {
        val current = outcome ?: return@LaunchedEffect
        if (current.deleted) {
            deleteModel.notices.post(current.message)
            model.close()
            onClose()
        } else if (outcomeText != null) {
            routeScope.launch { snackbar.showSnackbar(outcomeText) }
        }
        deleteModel.deletion.consumeOutcome()
    }
    LaunchedEffect(removed) {
        // Closed already: the route is only fading out.
        if (removed && !model.isClosed) {
            model.close()
            onClose()
        }
    }
    var chrome by rememberSaveable(stateSaver = PlayerChrome.Saver) { mutableStateOf(PlayerChrome()) }
    var touching by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val player = state.player?.takeIf { state.failure == null }
    val playing = player?.let { rememberIsPlaying(it) } ?: false
    if (player != null) OnPlayRequested(player) { chrome = chrome.playRequested() }
    // Real-time main dispatcher, like the Media3 observers (PlayerStates.kt): not the composition's effect clock.
    // The menu is another window and its touches are not seen here: open counts as touching.
    LaunchedEffect(chrome, playing, touching, menu) {
        if (chrome.autoHides(playing, touching || menu)) {
            withContext(Dispatchers.Main.immediate) {
                delay(PlayerChrome.AUTO_HIDE_MS)
                chrome = chrome.autoHidden()
            }
        }
    }
    BackHandler {
        model.close()
        onClose()
    }
    // ADR 0019, D1: with a grace period the vault stays open in the background, so playback stops here.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player?.pause() }
    MediaVolumeKeys()
    SystemBars(hidden = chrome.systemBarsHidden(failed = state.failure != null))
    PlayerScreen(
        state = state,
        chrome = chrome,
        playing = playing,
        onToggleFullscreen = { chrome = chrome.toggleFullscreen() },
        onTapCenter = {
            player?.pause()
            chrome = chrome.tapCenter()
        },
        onTapOutsideCenter = { chrome = chrome.tapOutsideCenter() },
        onTouchingChange = { touching = it },
        onRetry = model::retry,
        onClose = {
            model.close()
            onClose()
        },
        onLock = {
            model.close()
            onLock()
        },
        onMove = { moveModel.mover.open(setOf(video.id)) },
        onDelete = {
            player?.pause()
            deleteModel.deletion.request(setOf(video.id))
        },
        deleting = deleting,
        onExport = {
            player?.pause()
            exportModel.export.request(setOf(video.id))
        },
        menu = menu,
        onMenuChange = { menu = it },
    )
    Box(Modifier.fillMaxSize()) {
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).safeDrawingPadding())
    }
    MoveToFolderHost(moveModel.mover, snackbar)
    DeleteMediaHost(deleteModel.deletion, snackbar, showOutcome = false)
    ExportConfirmationHost(exportModel.export)
}

@Composable
fun PlayerScreen(
    state: PlayerState<Player>,
    chrome: PlayerChrome,
    playing: Boolean,
    onToggleFullscreen: () -> Unit,
    onTapCenter: () -> Unit,
    onTapOutsideCenter: () -> Unit,
    onTouchingChange: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    onLock: () -> Unit,
    onMove: () -> Unit = {},
    onDelete: () -> Unit = {},
    deleting: Boolean = false,
    onExport: () -> Unit = {},
    menu: Boolean = false,
    onMenuChange: (Boolean) -> Unit = {},
) {
    val touchingChange by rememberUpdatedState(onTouchingChange)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Observes every touch without consuming it, so the auto-hide waits while a finger is down.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var down = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val now = event.changes.any { it.pressed }
                        if (now != down) {
                            down = now
                            touchingChange(now)
                        }
                    }
                }
            }.testTag(PlayerTags.SCREEN),
    ) {
        val player = state.player
        val playable = player != null && state.failure == null
        val overlay = chrome.overlayVisible(playable)
        if (playable) VideoContent(player, chrome, playing, onTapCenter, onTapOutsideCenter)
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (overlay) {
                TopActions(onClose, onLock) {
                    MediaActionsMenu(
                        expanded = menu,
                        onExpandedChange = onMenuChange,
                        actions =
                            listOf(
                                MediaAction(stringResource(R.string.move_to_folder), PlayerTags.MOVE, onClick = onMove),
                                MediaAction(
                                    label = stringResource(R.string.export_action),
                                    tag = PlayerTags.EXPORT,
                                    onClick = onExport,
                                ),
                                MediaAction(
                                    label = stringResource(R.string.delete_media_action),
                                    tag = PlayerTags.DELETE,
                                    enabled = !deleting,
                                    onClick = onDelete,
                                ),
                            ),
                        modifier = Modifier.testTag(PlayerTags.MENU),
                        tint = Color.White,
                    )
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    state.failure == VideoFailure.UNSUPPORTED -> {
                        EmptyState(
                            icon = VaultIcons.Error,
                            title = stringResource(R.string.player_unsupported_title),
                            message = stringResource(R.string.player_unsupported_message),
                            modifier = Modifier.testTag(PlayerTags.UNSUPPORTED),
                        )
                    }

                    state.failure == VideoFailure.UNREADABLE -> {
                        Box(Modifier.testTag(PlayerTags.UNREADABLE)) {
                            ErrorState(
                                message = stringResource(R.string.player_unreadable_message),
                                onRetry = onRetry,
                                title = stringResource(R.string.player_unreadable_title),
                            )
                        }
                    }

                    player == null -> {
                        LoadingState()
                    }

                    else -> {
                        BufferingIndicator(player, Modifier.align(Alignment.Center))
                    }
                }
            }
            if (playable && overlay) PlayerControls(player, chrome.fullscreen, onToggleFullscreen)
        }
    }
}

@Composable
private fun TopActions(
    onClose: () -> Unit,
    onLock: () -> Unit,
    menu: @Composable () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose, modifier = Modifier.testTag(PlayerTags.CLOSE)) {
            Icon(
                painter = painterResource(VaultIcons.Close),
                contentDescription = stringResource(R.string.player_close),
                tint = Color.White,
            )
        }
        Box(Modifier.weight(1f))
        TextButton(onClick = onLock, modifier = Modifier.testTag(PlayerTags.LOCK)) {
            Text(stringResource(R.string.action_lock))
        }
        menu()
    }
}

/**
 * A tap near the center pauses and shows the overlay and the system bars;
 * elsewhere it toggles the overlay in full screen. The accessibility click
 * is the center tap.
 */
@Composable
private fun VideoContent(
    player: Player,
    chrome: PlayerChrome,
    playing: Boolean,
    onTapCenter: () -> Unit,
    onTapOutsideCenter: () -> Unit,
) {
    val description = stringResource(R.string.player_video)
    val centerLabel =
        stringResource(if (playing) R.string.player_pause_show_controls else R.string.player_show_controls)
    val center by rememberUpdatedState(onTapCenter)
    val outside by rememberUpdatedState(onTapOutsideCenter)
    KeepScreenOnWhilePlaying(player)
    VideoFrame(
        player = player,
        modifier =
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (PlayerTapZone.isCenter(offset.x, offset.y, size.width, size.height)) center() else outside()
                    }
                }.testTag(PlayerTags.SURFACE)
                .semantics {
                    contentDescription = description
                    if (playing || chrome.fullscreen) {
                        onClick(label = centerLabel) {
                            center()
                            true
                        }
                    }
                },
    )
}

/** Whether the player is playing, from its listener (called on the main thread). */
@Composable
private fun rememberIsPlaying(player: Player): Boolean {
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    DisposableEffect(player) {
        val listener =
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playing = isPlaying
                }
            }
        playing = player.isPlaying
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    return playing
}

/** A user play request (not a rebuffer, audio focus or end of media). */
@Composable
private fun OnPlayRequested(
    player: Player,
    onPlay: () -> Unit,
) {
    val play by rememberUpdatedState(onPlay)
    DisposableEffect(player) {
        val listener =
            object : Player.Listener {
                override fun onPlayWhenReadyChanged(
                    playWhenReady: Boolean,
                    reason: Int,
                ) {
                    if (playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) play()
                }
            }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
}

@Composable
private fun BufferingIndicator(
    player: Player,
    modifier: Modifier = Modifier,
) {
    var buffering by remember(player) { mutableStateOf(player.playbackState == Player.STATE_BUFFERING) }
    DisposableEffect(player) {
        val listener =
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    buffering = playbackState == Player.STATE_BUFFERING
                }
            }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    if (buffering) {
        val description = stringResource(R.string.player_buffering)
        CircularProgressIndicator(
            color = Color.White,
            modifier = modifier.testTag(PlayerTags.BUFFERING).semantics { contentDescription = description },
        )
    }
}

/** `keepScreenOn` on the window's view while the player is playing; never a wake lock (ADR 0016, D2). */
@Composable
private fun KeepScreenOnWhilePlaying(player: Player) {
    val view = LocalView.current
    DisposableEffect(player, view) {
        val listener =
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    view.keepScreenOn = isPlaying
                }
            }
        view.keepScreenOn = player.isPlaying
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            view.keepScreenOn = false
        }
    }
}

/** Volume keys adjust the media stream while the player is shown, even when nothing is playing. */
@Composable
private fun MediaVolumeKeys() {
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        val previous = activity?.volumeControlStream ?: AudioManager.USE_DEFAULT_STREAM_TYPE
        activity?.volumeControlStream = AudioManager.STREAM_MUSIC
        onDispose { activity?.volumeControlStream = previous }
    }
}

/** Full screen hides the status and navigation bars (a swipe shows them briefly); leaving restores them. */
@Composable
private fun SystemBars(hidden: Boolean) {
    val window = LocalActivity.current?.window
    val view = LocalView.current
    DisposableEffect(window, view, hidden) {
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (hidden) {
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}
