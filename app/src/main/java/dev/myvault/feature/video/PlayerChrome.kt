package dev.myvault.feature.video

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver

/**
 * Full screen and overlay visibility (close/lock row and controls). Entering
 * full screen hides the overlay; a tap on the video toggles it while in full
 * screen; leaving full screen shows it again. Only two booleans, no private
 * data, so it is saved across rotation.
 */
@Immutable
data class PlayerChrome(
    val fullscreen: Boolean = false,
    val overlayShown: Boolean = true,
) {
    fun toggleFullscreen(): PlayerChrome =
        if (fullscreen) PlayerChrome() else PlayerChrome(fullscreen = true, overlayShown = false)

    fun tapVideo(): PlayerChrome = if (fullscreen) copy(overlayShown = !overlayShown) else this

    /** Loading and failure states always show the overlay, so the player can still be closed. */
    fun overlayVisible(playable: Boolean): Boolean = !playable || overlayShown

    companion object {
        val Saver: Saver<PlayerChrome, Any> =
            listSaver(
                save = { listOf(it.fullscreen, it.overlayShown) },
                restore = { PlayerChrome(fullscreen = it[0], overlayShown = it[1]) },
            )
    }
}
