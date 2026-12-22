package dev.myvault.feature.video

import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Parcel
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.MainActivity
import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultNavTags
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.core.session.GateState
import dev.myvault.domain.model.AutoLockTimeout
import dev.myvault.feature.gallery.GalleryTags
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.VideoFixtures
import dev.myvault.testing.waitForTag
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Gallery -> player route with a real encrypted MP4, on the disposable test installation. */
@RunWith(AndroidJUnit4::class)
class PlayerFlowTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(vault).around(compose)
    private var sources: File? = null

    @After fun tearDown() {
        compose.runOnUiThread { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        sources?.deleteRecursively()
    }

    private fun seed(
        seconds: Int = 12,
        prepare: (VideoFixtures.Video) -> Unit = {},
    ): String {
        compose.waitForTag(StatusStateTags.EMPTY)
        val directory =
            File(compose.activity.noBackupFilesDir, "test-player-flow-${UUID.randomUUID()}").apply { mkdirs() }
        sources = directory
        val video = VideoFixtures.writeNoiseMp4(File(directory, "source"), 640, 360, seconds, 4_000_000)
        prepare(video)
        return runBlocking { VideoFixtures.store(vault.container, video) }
    }

    private fun open(id: String) {
        compose.waitForTag(GalleryTags.media(id), 20_000)
        compose.onNodeWithTag(GalleryTags.media(id)).performClick()
        compose.waitForTag(PlayerTags.SCREEN, 20_000)
    }

    private fun label(tag: String): String {
        val config = compose.onNodeWithTag(tag).fetchSemanticsNode().config
        return if (SemanticsProperties.ContentDescription in config) {
            config[SemanticsProperties.ContentDescription].joinToString()
        } else {
            ""
        }
    }

    private fun waitForLabel(
        tag: String,
        text: String,
    ) = compose.waitUntil(20_000) { runCatching { label(tag).contains(text) }.getOrDefault(false) }

    private fun position(): String =
        compose
            .onNodeWithTag(PlayerTags.POSITION)
            .fetchSemanticsNode()
            .config[SemanticsProperties.Text]
            .joinToString()

    private fun anyViewKeepsScreenOn(view: View): Boolean =
        view.keepScreenOn ||
            (view is ViewGroup && (0 until view.childCount).any { anyViewKeepsScreenOn(view.getChildAt(it)) })

    private fun systemBarsVisible(): Boolean {
        var visible = true
        compose.runOnUiThread {
            val insets = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
            visible = insets?.let {
                it.isVisible(WindowInsetsCompat.Type.statusBars()) &&
                    it.isVisible(WindowInsetsCompat.Type.navigationBars())
            } ?: true
        }
        return visible
    }

    private fun systemBarsHidden(): Boolean {
        var hidden = false
        compose.runOnUiThread {
            val insets = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
            hidden = insets?.let {
                !it.isVisible(WindowInsetsCompat.Type.statusBars()) &&
                    !it.isVisible(WindowInsetsCompat.Type.navigationBars())
            } ?: false
        }
        return hidden
    }

    private val overlayTags =
        listOf(
            PlayerTags.CLOSE,
            PlayerTags.LOCK,
            PlayerTags.PLAY_PAUSE,
            PlayerTags.MUTE,
            PlayerTags.SEEK,
            PlayerTags.POSITION,
            PlayerTags.FULLSCREEN,
        )

    private fun overlayShown(): Boolean =
        overlayTags.all {
            compose.onAllNodes(hasTestTag(it)).fetchSemanticsNodes().isNotEmpty()
        }

    private fun overlayHidden(): Boolean =
        overlayTags.all {
            compose.onAllNodes(hasTestTag(it)).fetchSemanticsNodes().isEmpty()
        }

    private fun tapLabel(): String? {
        val config = compose.onNodeWithTag(PlayerTags.SURFACE).fetchSemanticsNode().config
        return if (SemanticsActions.OnClick in config) config[SemanticsActions.OnClick].label else null
    }

    private fun playing(): Boolean = anyViewKeepsScreenOn(compose.activity.window.decorView)

    /** Left edge, vertical middle: outside the center zone and clear of every control. */
    private fun tapOutsideCenter() =
        compose.onNodeWithTag(PlayerTags.SURFACE).performTouchInput {
            click(percentOffset(0.1f, 0.5f))
        }

    private fun tapCenter() = compose.onNodeWithTag(PlayerTags.SURFACE).performTouchInput { click(center) }

    /** Waits for the overlay to hide by itself and returns how long it took from [since]. */
    private fun awaitAutoHide(since: Long): Long {
        compose.waitUntil(10_000) { overlayHidden() }
        return SystemClock.uptimeMillis() - since
    }

    @Test fun opensInFullscreenAndControlsAutoHideWhilePlaying() {
        val id = seed()
        open(id)
        compose.onNodeWithTag(VaultNavTags.item(TopLevelDestination.GALLERY)).assertDoesNotExist()
        compose.waitForTag(PlayerTags.SURFACE, 20_000)
        // Full screen from the start, with the controls shown until playback has run for 2 s.
        compose.waitUntil(5_000) { systemBarsHidden() }
        compose.waitUntil(10_000) { playing() }
        val started = SystemClock.uptimeMillis()
        assertEquals(1, vault.container.videos.activePlayers)
        assertEquals(AudioManager.STREAM_MUSIC, compose.activity.volumeControlStream)
        val hiddenAfter = awaitAutoHide(started)
        assertTrue("hid after $hiddenAfter ms", hiddenAfter >= 1_500)
        assertTrue(systemBarsHidden())
        assertEquals("Pausar e mostrar controles", tapLabel())

        // Outside the center, a tap shows the controls in full screen; they hide again after 2 s.
        tapOutsideCenter()
        compose.waitUntil(5_000) { overlayShown() }
        val shown = SystemClock.uptimeMillis()
        waitForLabel(PlayerTags.FULLSCREEN, "Sair da tela cheia")
        assertTrue(systemBarsHidden())
        assertTrue(playing())
        assertTrue(awaitAutoHide(shown) >= 1_500)

        // Near the center, a tap pauses and shows the controls and the system bars; paused, they stay.
        tapCenter()
        compose.waitUntil(5_000) { systemBarsVisible() }
        compose.waitUntil(5_000) { overlayShown() }
        waitForLabel(PlayerTags.PLAY_PAUSE, "Reproduzir")
        waitForLabel(PlayerTags.FULLSCREEN, "Tela cheia")
        compose.waitUntil(5_000) { !playing() }
        Thread.sleep(3_000)
        assertTrue(overlayShown())
        assertTrue(systemBarsVisible())
        // Windowed and paused, the video has no click action.
        assertEquals(null, tapLabel())
        tapCenter()
        assertTrue(overlayShown())
        assertTrue(systemBarsVisible())
        val position = position()

        compose.onNodeWithTag(PlayerTags.MUTE).performClick()
        waitForLabel(PlayerTags.MUTE, "Ativar som")
        compose.onNodeWithTag(PlayerTags.MUTE).performClick()
        waitForLabel(PlayerTags.MUTE, "Silenciar")
        assertTrue(label(PlayerTags.SEEK).contains("Posição do vídeo"))
        assertEquals(position, position())

        // Play returns to full screen and the controls hide again.
        compose.onNodeWithTag(PlayerTags.PLAY_PAUSE).performClick()
        val resumed = SystemClock.uptimeMillis()
        compose.waitUntil(5_000) { systemBarsHidden() }
        compose.waitUntil(5_000) { playing() }
        assertTrue(awaitAutoHide(resumed) >= 1_500)

        // The full screen button: leaving keeps the controls while playing; entering hides them at once.
        tapOutsideCenter()
        compose.waitUntil(5_000) { overlayShown() }
        compose.onNodeWithTag(PlayerTags.FULLSCREEN).performClick()
        compose.waitUntil(5_000) { systemBarsVisible() }
        Thread.sleep(3_000)
        assertTrue(overlayShown())
        assertTrue(playing())
        compose.onNodeWithTag(PlayerTags.FULLSCREEN).performClick()
        compose.waitUntil(5_000) { systemBarsHidden() }
        compose.waitUntil(1_000) { overlayHidden() }

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForTag(GalleryTags.GRID)
        compose.onNodeWithTag(PlayerTags.SCREEN).assertDoesNotExist()
        assertEquals(0, vault.container.videos.activePlayers)
        assertEquals(AudioManager.USE_DEFAULT_STREAM_TYPE, compose.activity.volumeControlStream)
        assertFalse(playing())
        compose.waitUntil(5_000) { systemBarsVisible() }
    }

    @Test fun rotationKeepsThePlayerWithoutSavingTheIdAndLockReleasesIt() {
        val id = seed(seconds = 20)
        open(id)
        compose.waitForTag(PlayerTags.SURFACE, 20_000)
        compose.waitUntil(10_000) { playing() }
        awaitAutoHide(SystemClock.uptimeMillis())
        tapOutsideCenter()
        compose.waitUntil(5_000) { overlayShown() }
        val before = position()
        // Hidden again before saving state: the test registry ignores the root until it resumes again.
        awaitAutoHide(SystemClock.uptimeMillis())
        val saved = Bundle()
        compose.runOnUiThread {
            InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(compose.activity, saved)
        }
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(saved)
            val bytes = parcel.marshall()
            assertFalse(bytes.toString(Charsets.UTF_8).contains(id))
            assertFalse(bytes.toString(Charsets.UTF_16LE).contains(id))
        } finally {
            parcel.recycle()
        }
        compose.runOnUiThread { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(10_000) {
            compose.activity.resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }
        compose.waitForTag(PlayerTags.SURFACE, 20_000)
        // Same player: still one, still in full screen with the controls hidden.
        assertEquals(1, vault.container.videos.activePlayers)
        assertTrue(overlayHidden())
        compose.waitUntil(5_000) { systemBarsHidden() }
        // The position did not restart.
        tapOutsideCenter()
        compose.waitUntil(5_000) { overlayShown() }
        assertTrue(position() >= before)
        assertEquals(GateState.UNLOCKED, vault.container.vaultAccess.gateState.value)

        compose.onNodeWithTag(PlayerTags.LOCK).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag(PlayerTags.SCREEN)).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(GateState.LOCKED, vault.container.vaultAccess.gateState.value)
        assertEquals(0, vault.container.videos.activePlayers)
        compose.waitUntil(5_000) { systemBarsVisible() }
    }

    @Test fun systemLockWhilePlayingReleasesThePlayer() {
        val id = seed()
        open(id)
        compose.waitForTag(PlayerTags.SURFACE, 20_000)
        compose.runOnUiThread { vault.container.vaultAccess.lock() }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag(PlayerTags.SCREEN)).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(0, vault.container.videos.activePlayers)
    }

    @Test fun corruptedVideoShowsTheGenericReadErrorAndCanBeClosed() {
        val id = seed(seconds = 6)
        VideoFixtures.corrupt(runBlocking { VideoFixtures.objectFile(vault.container, id) }, 0.5)
        open(id)
        compose.waitForTag(PlayerTags.UNREADABLE, 20_000)
        compose.onNodeWithTag(PlayerTags.SURFACE).assertDoesNotExist()
        assertEquals(0, vault.container.videos.activePlayers)
        compose.onNodeWithTag(PlayerTags.CLOSE).performClick()
        compose.waitForTag(GalleryTags.GRID)
    }

    @Test fun unsupportedVideoShowsTheFormatMessage() {
        val id = seed(seconds = 3) { VideoFixtures.tamperCodec(it.file) }
        open(id)
        compose.waitForTag(PlayerTags.UNSUPPORTED, 20_000)
        compose.onNodeWithTag(PlayerTags.UNREADABLE).assertDoesNotExist()
        assertEquals(0, vault.container.videos.activePlayers)
    }

    /** ADR 0019, D1: with a grace period the vault stays open in the background, and playback pauses. */
    @Test fun goingToTheBackgroundDuringTheGracePeriodPausesPlayback() {
        val id = seed()
        assertTrue(runBlocking { vault.container.preferences.setAutoLock(AutoLockTimeout.MINUTE_1) })
        open(id)
        compose.waitUntil(10_000) { playing() }
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        assertTrue(vault.container.session.isUnlocked.value)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        assertTrue(vault.container.session.isUnlocked.value)
        compose.waitForTag(PlayerTags.SCREEN, 20_000)
        compose.waitUntil(5_000) { !playing() }
        assertEquals(1, vault.container.videos.activePlayers)
    }
}
