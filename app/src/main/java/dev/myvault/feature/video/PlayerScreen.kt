package dev.myvault.feature.video

import android.media.AudioManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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

object PlayerTags {
    const val SCREEN = "player_screen"
    const val SURFACE = "player_surface"
    const val CLOSE = "player_close"
    const val LOCK = "player_lock"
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
 * the screen stays on during playback (no wake lock).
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
    val state by model.state.collectAsState()
    var chrome by rememberSaveable(stateSaver = PlayerChrome.Saver) { mutableStateOf(PlayerChrome()) }
    BackHandler {
        model.close()
        onClose()
    }
    MediaVolumeKeys()
    SystemBars(hidden = chrome.fullscreen)
    PlayerScreen(
        state = state,
        chrome = chrome,
        onToggleFullscreen = { chrome = chrome.toggleFullscreen() },
        onTapVideo = { chrome = chrome.tapVideo() },
        onRetry = model::retry,
        onClose = {
            model.close()
            onClose()
        },
        onLock = {
            model.close()
            onLock()
        },
    )
}

@Composable
fun PlayerScreen(
    state: PlayerState<Player>,
    chrome: PlayerChrome,
    onToggleFullscreen: () -> Unit,
    onTapVideo: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    onLock: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag(PlayerTags.SCREEN),
    ) {
        val player = state.player
        val playable = player != null && state.failure == null
        val overlay = chrome.overlayVisible(playable)
        if (playable) VideoContent(player, chrome, onTapVideo)
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (overlay) TopActions(onClose, onLock)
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
    }
}

/** In full screen a tap on the video (or the accessibility click) shows or hides the overlay. */
@Composable
private fun VideoContent(
    player: Player,
    chrome: PlayerChrome,
    onTap: () -> Unit,
) {
    val description = stringResource(R.string.player_video)
    val tapLabel =
        stringResource(if (chrome.overlayShown) R.string.player_hide_controls else R.string.player_show_controls)
    KeepScreenOnWhilePlaying(player)
    VideoFrame(
        player = player,
        modifier =
            Modifier
                .fillMaxSize()
                .then(
                    if (chrome.fullscreen) {
                        Modifier.clickable(
                            interactionSource = null,
                            indication = null,
                            onClickLabel = tapLabel,
                            onClick = onTap,
                        )
                    } else {
                        Modifier
                    },
                ).testTag(PlayerTags.SURFACE)
                .semantics { contentDescription = description },
    )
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
