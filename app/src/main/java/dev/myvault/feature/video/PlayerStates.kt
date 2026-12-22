package dev.myvault.feature.video

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.modifiers.resizeWithContentScale
import androidx.media3.ui.compose.state.MuteButtonState
import androidx.media3.ui.compose.state.PlayPauseButtonState
import androidx.media3.ui.compose.state.PresentationState
import androidx.media3.ui.compose.state.ProgressStateWithTickInterval
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * Media3's Compose state holders observe the player from a coroutine. The
 * player must only be touched on its application thread (main), so these
 * wrappers pin every observer, including its cancellation cleanup, to the
 * main dispatcher instead of inheriting the composition's effect context.
 * In the app the two are the same; a Compose test dispatcher may resume a
 * cancelled observer elsewhere, which Media3 rejects.
 */

@OptIn(UnstableApi::class)
@Composable
internal fun rememberPlayPauseState(player: Player): PlayPauseButtonState =
    rememberObserved(player, ::PlayPauseButtonState) { observe() }

@OptIn(UnstableApi::class)
@Composable
internal fun rememberMuteState(player: Player): MuteButtonState =
    rememberObserved(player, ::MuteButtonState) { observe() }

@OptIn(UnstableApi::class)
@Composable
internal fun rememberProgressState(
    player: Player,
    tickIntervalMs: Long,
): ProgressStateWithTickInterval {
    val scope = rememberCoroutineScope { Dispatchers.Main.immediate }
    return rememberObserved(player, { ProgressStateWithTickInterval(it, tickIntervalMs, scope) }) { observe() }
}

/** [PlayerSurface] scaled to fit, with a black shutter until the first frame (like Media3's `ContentFrame`). */
@OptIn(UnstableApi::class)
@Composable
internal fun VideoFrame(
    player: Player,
    modifier: Modifier = Modifier,
) {
    val presentation = rememberObserved(player, { PresentationState() }) { observe(player) }
    Box(modifier, contentAlignment = Alignment.Center) {
        PlayerSurface(
            player = player,
            modifier = Modifier.resizeWithContentScale(ContentScale.Fit, presentation.videoSizeDp),
        )
        if (presentation.coverSurface) Box(Modifier.matchParentSize().background(Color.Black))
    }
}

@Composable
private fun <S : Any> rememberObserved(
    player: Player,
    create: (Player) -> S,
    observe: suspend S.() -> Unit,
): S {
    val state = remember(player) { create(player) }
    LaunchedEffect(state) { withContext(Dispatchers.Main.immediate) { state.observe() } }
    return state
}
