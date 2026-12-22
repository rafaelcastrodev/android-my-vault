package dev.myvault.feature.video

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import dev.myvault.R
import dev.myvault.core.designsystem.component.VaultIcons
import java.util.Locale

/**
 * Material 3 controls over Media3's Compose state holders (ADR 0016, D1):
 * play/pause, seek with position and duration, mute and full screen. Each
 * control has an accessible label; the seek bar announces "position of
 * duration".
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerControls(
    player: Player,
    fullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playPause = rememberPlayPauseState(player)
    val mute = rememberMuteState(player)
    val progress = rememberProgressState(player, TICK_INTERVAL_MS)
    // Position shown while the thumb is dragged; the seek happens when the drag ends.
    var scrubbing by remember(player) { mutableStateOf<Float?>(null) }
    val duration = progress.durationMs.takeIf { it > 0 }
    val position = scrubbing?.toLong() ?: progress.currentPositionMs.coerceAtLeast(0)
    val positionText = PlayerFormat.time(position)
    val durationText = duration?.let(PlayerFormat::time) ?: PlayerFormat.UNKNOWN
    val slider = remember(player, duration) { SliderState(0f, 0, 0f..(duration ?: 1L).toFloat()) }
    // Follows playback except while the thumb is held.
    SideEffect { if (scrubbing == null) slider.value = position.toFloat() }
    val seekLabel = stringResource(R.string.player_seek)
    val seekState = stringResource(R.string.player_position_state, positionText, durationText)
    Column(
        modifier
            .fillMaxWidth()
            .background(CONTROLS_SCRIM)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = positionText,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier.widthIn(min = 48.dp).testTag(PlayerTags.POSITION),
            )
            Slider(
                state = slider,
                onValueChange = {
                    scrubbing = it
                    slider.value = it
                },
                onValueChangeFinished = {
                    scrubbing?.let { player.seekTo(it.toLong()) }
                    scrubbing = null
                },
                enabled = duration != null,
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                        .testTag(PlayerTags.SEEK)
                        .semantics {
                            contentDescription = seekLabel
                            stateDescription = seekState
                        },
            )
            Text(
                text = durationText,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier.widthIn(min = 48.dp).testTag(PlayerTags.DURATION),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            ControlButton(
                icon = if (playPause.showPlay) VaultIcons.PlayFilled else VaultIcons.PauseFilled,
                label = stringResource(if (playPause.showPlay) R.string.player_play else R.string.player_pause),
                enabled = playPause.isEnabled,
                onClick = playPause::onClick,
                tag = PlayerTags.PLAY_PAUSE,
            )
            ControlButton(
                icon = if (mute.showMuted) VaultIcons.VolumeOff else VaultIcons.VolumeUp,
                label = stringResource(if (mute.showMuted) R.string.player_unmute else R.string.player_mute),
                enabled = mute.isEnabled,
                onClick = mute::onClick,
                tag = PlayerTags.MUTE,
            )
            Box(Modifier.weight(1f))
            ControlButton(
                icon = if (fullscreen) VaultIcons.FullscreenExit else VaultIcons.Fullscreen,
                label =
                    stringResource(
                        if (fullscreen) R.string.player_fullscreen_exit else R.string.player_fullscreen_enter,
                    ),
                enabled = true,
                onClick = onToggleFullscreen,
                tag = PlayerTags.FULLSCREEN,
            )
        }
    }
}

@Composable
private fun ControlButton(
    icon: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    tag: String,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag)) {
        Icon(painter = painterResource(icon), contentDescription = label, tint = Color.White)
    }
}

/** "0:42", "12:05", "1:02:03". */
object PlayerFormat {
    const val UNKNOWN = "--:--"

    fun time(ms: Long): String {
        val totalSeconds = ms.coerceAtLeast(0) / 1000
        val hours = totalSeconds / 3600
        val minutes = totalSeconds % 3600 / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            "%d:%02d:%02d".format(Locale.ROOT, hours, minutes, seconds)
        } else {
            "%d:%02d".format(Locale.ROOT, minutes, seconds)
        }
    }
}

private const val TICK_INTERVAL_MS = 500L
private val CONTROLS_SCRIM = Color(0x99000000)
