package dev.myvault.feature.video

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import kotlin.math.abs

/**
 * Full screen and overlay visibility (close/lock row and controls).
 *
 * - The player opens in full screen with the overlay shown; while playing in
 *   full screen, the overlay hides [AUTO_HIDE_MS] after the last touch.
 * - Starting playback (a play request) returns to full screen.
 * - A tap near the center pauses (done by the caller) and shows the overlay
 *   and the system bars.
 * - Elsewhere, a tap toggles the overlay while in full screen.
 * - The full screen button still toggles: entering hides the overlay,
 *   leaving shows it.
 *
 * Only two booleans, no private data, so it is saved across rotation.
 */
@Immutable
data class PlayerChrome(
    val fullscreen: Boolean = true,
    val overlayShown: Boolean = true,
) {
    fun toggleFullscreen(): PlayerChrome =
        if (fullscreen) WINDOWED else PlayerChrome(fullscreen = true, overlayShown = false)

    fun playRequested(): PlayerChrome = PlayerChrome(fullscreen = true, overlayShown = true)

    /** The caller pauses the player. */
    fun tapCenter(): PlayerChrome = WINDOWED

    fun tapOutsideCenter(): PlayerChrome = if (fullscreen) copy(overlayShown = !overlayShown) else this

    fun autoHidden(): PlayerChrome = if (fullscreen) copy(overlayShown = false) else this

    /** The overlay hides by itself only in full screen, while playing and with no finger on the screen. */
    fun autoHides(
        playing: Boolean,
        touching: Boolean,
    ): Boolean = fullscreen && overlayShown && playing && !touching

    /** Loading and failure states always show the overlay, so the player can still be closed. */
    fun overlayVisible(playable: Boolean): Boolean = !playable || overlayShown

    /** A failure shows the system bars even in full screen. */
    fun systemBarsHidden(failed: Boolean): Boolean = fullscreen && !failed

    companion object {
        const val AUTO_HIDE_MS = 2_000L
        val WINDOWED = PlayerChrome(fullscreen = false, overlayShown = true)

        val Saver: Saver<PlayerChrome, Any> =
            listSaver(
                save = { listOf(it.fullscreen, it.overlayShown) },
                restore = { PlayerChrome(fullscreen = it[0], overlayShown = it[1]) },
            )
    }
}

/** The center zone is the middle half of the video area on each axis. */
object PlayerTapZone {
    private const val HALF_EXTENT = 0.25f

    fun isCenter(
        x: Float,
        y: Float,
        width: Int,
        height: Int,
    ): Boolean =
        width > 0 &&
            height > 0 &&
            abs(x - width / 2f) <= width * HALF_EXTENT &&
            abs(y - height / 2f) <= height * HALF_EXTENT
}
