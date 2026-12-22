package dev.myvault.feature.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerChromeTest {
    @Test fun startsWindowedWithTheOverlay() {
        val chrome = PlayerChrome()
        assertFalse(chrome.fullscreen)
        assertTrue(chrome.overlayVisible(playable = true))
    }

    @Test fun enteringFullscreenHidesTheOverlay() {
        val chrome = PlayerChrome().toggleFullscreen()
        assertTrue(chrome.fullscreen)
        assertFalse(chrome.overlayVisible(playable = true))
    }

    @Test fun tapTogglesTheOverlayOnlyInFullscreen() {
        val fullscreen = PlayerChrome().toggleFullscreen()
        val shown = fullscreen.tapVideo()
        assertTrue(shown.fullscreen)
        assertTrue(shown.overlayVisible(playable = true))
        assertFalse(shown.tapVideo().overlayVisible(playable = true))
        assertEquals(PlayerChrome(), PlayerChrome().tapVideo())
    }

    @Test fun leavingFullscreenShowsTheOverlay() {
        val left = PlayerChrome().toggleFullscreen().toggleFullscreen()
        assertEquals(PlayerChrome(), left)
        assertEquals(PlayerChrome(), PlayerChrome().toggleFullscreen().tapVideo().toggleFullscreen())
    }

    @Test fun loadingAndFailuresKeepTheOverlay() {
        val hidden = PlayerChrome().toggleFullscreen()
        assertTrue(hidden.overlayVisible(playable = false))
    }
}
