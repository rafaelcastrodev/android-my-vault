package dev.myvault.feature.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerChromeTest {
    private val windowed = PlayerChrome.WINDOWED

    @Test fun opensInFullscreenWithTheOverlay() {
        val chrome = PlayerChrome()
        assertTrue(chrome.fullscreen)
        assertTrue(chrome.overlayVisible(playable = true))
        assertTrue(chrome.systemBarsHidden(failed = false))
    }

    @Test fun autoHidesOnlyInFullscreenWhilePlayingAndUntouched() {
        val chrome = PlayerChrome()
        assertTrue(chrome.autoHides(playing = true, touching = false))
        assertFalse(chrome.autoHides(playing = false, touching = false))
        assertFalse(chrome.autoHides(playing = true, touching = true))
        assertFalse(windowed.autoHides(playing = true, touching = false))
        assertFalse(chrome.autoHidden().autoHides(playing = true, touching = false))
        assertEquals(PlayerChrome(fullscreen = true, overlayShown = false), chrome.autoHidden())
        assertEquals(windowed, windowed.autoHidden())
        assertEquals(2_000L, PlayerChrome.AUTO_HIDE_MS)
    }

    @Test fun playRequestReturnsToFullscreenWithTheOverlay() {
        assertEquals(PlayerChrome(), windowed.playRequested())
        assertEquals(PlayerChrome(), PlayerChrome().autoHidden().playRequested())
    }

    @Test fun centerTapShowsTheOverlayAndTheSystemBars() {
        val hidden = PlayerChrome().autoHidden()
        val tapped = hidden.tapCenter()
        assertEquals(windowed, tapped)
        assertTrue(tapped.overlayVisible(playable = true))
        assertFalse(tapped.systemBarsHidden(failed = false))
        assertEquals(windowed, windowed.tapCenter())
    }

    @Test fun tapOutsideCenterTogglesTheOverlayOnlyInFullscreen() {
        val hidden = PlayerChrome().autoHidden()
        val shown = hidden.tapOutsideCenter()
        assertTrue(shown.fullscreen)
        assertTrue(shown.overlayShown)
        assertEquals(hidden, shown.tapOutsideCenter())
        assertEquals(windowed, windowed.tapOutsideCenter())
    }

    @Test fun fullscreenButtonHidesOnEnterAndShowsOnLeave() {
        val entered = windowed.toggleFullscreen()
        assertTrue(entered.fullscreen)
        assertFalse(entered.overlayVisible(playable = true))
        assertEquals(windowed, entered.toggleFullscreen())
        assertEquals(windowed, PlayerChrome().toggleFullscreen())
    }

    @Test fun loadingAndFailuresKeepTheOverlayAndFailuresShowTheBars() {
        val hidden = PlayerChrome().autoHidden()
        assertTrue(hidden.overlayVisible(playable = false))
        assertFalse(hidden.systemBarsHidden(failed = true))
    }

    @Test fun centerZoneIsTheMiddleHalfOnEachAxis() {
        assertTrue(PlayerTapZone.isCenter(500f, 1000f, 1000, 2000))
        assertTrue(PlayerTapZone.isCenter(250f, 500f, 1000, 2000))
        assertTrue(PlayerTapZone.isCenter(750f, 1500f, 1000, 2000))
        assertFalse(PlayerTapZone.isCenter(249f, 1000f, 1000, 2000))
        assertFalse(PlayerTapZone.isCenter(500f, 1501f, 1000, 2000))
        assertFalse(PlayerTapZone.isCenter(100f, 800f, 1000, 2000))
        assertFalse(PlayerTapZone.isCenter(0f, 0f, 0, 0))
    }
}
