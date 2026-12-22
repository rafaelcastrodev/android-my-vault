package dev.myvault.feature.video

import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Parcel
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.MainActivity
import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultNavTags
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.core.session.GateState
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

    private fun statusBarsVisible(): Boolean {
        var visible = true
        compose.runOnUiThread {
            val insets = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
            visible = insets?.isVisible(WindowInsetsCompat.Type.statusBars()) ?: true
        }
        return visible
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

    @Test fun controlsWorkAndBackReleasesThePlayer() {
        val id = seed()
        open(id)
        compose.onNodeWithTag(VaultNavTags.item(TopLevelDestination.GALLERY)).assertDoesNotExist()
        compose.waitForTag(PlayerTags.SURFACE, 20_000)
        waitForLabel(PlayerTags.PLAY_PAUSE, "Pausar")
        assertEquals(1, vault.container.videos.activePlayers)
        assertEquals(AudioManager.STREAM_MUSIC, compose.activity.volumeControlStream)
        compose.waitUntil(5_000) { anyViewKeepsScreenOn(compose.activity.window.decorView) }
        compose.waitUntil(10_000) { position() != "0:00" }
        assertEquals(
            "0:12",
            compose
                .onNodeWithTag(
                    PlayerTags.DURATION,
                ).fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString(),
        )

        compose.onNodeWithTag(PlayerTags.PLAY_PAUSE).performClick()
        waitForLabel(PlayerTags.PLAY_PAUSE, "Reproduzir")
        compose.waitUntil(5_000) { !anyViewKeepsScreenOn(compose.activity.window.decorView) }
        compose.onNodeWithTag(PlayerTags.PLAY_PAUSE).performClick()
        waitForLabel(PlayerTags.PLAY_PAUSE, "Pausar")

        compose.onNodeWithTag(PlayerTags.MUTE).performClick()
        waitForLabel(PlayerTags.MUTE, "Ativar som")
        compose.onNodeWithTag(PlayerTags.MUTE).performClick()
        waitForLabel(PlayerTags.MUTE, "Silenciar")

        assertTrue(statusBarsVisible())
        assertTrue(label(PlayerTags.SEEK).contains("Posição do vídeo"))
        // Windowed: the video is not a tap target.
        assertEquals(null, tapLabel())

        // Full screen hides the system bars and the whole overlay; the video stays.
        compose.onNodeWithTag(PlayerTags.FULLSCREEN).performClick()
        compose.waitUntil(5_000) { !statusBarsVisible() }
        compose.waitUntil(5_000) { overlayHidden() }
        compose.onNodeWithTag(PlayerTags.SURFACE).assertExists()
        assertEquals("Mostrar controles", tapLabel())

        // A tap shows the overlay without leaving full screen; another hides it.
        compose.onNodeWithTag(PlayerTags.SURFACE).performClick()
        compose.waitUntil(5_000) { overlayShown() }
        waitForLabel(PlayerTags.FULLSCREEN, "Sair da tela cheia")
        assertEquals("Ocultar controles", tapLabel())
        assertFalse(statusBarsVisible())
        compose.onNodeWithTag(PlayerTags.SURFACE).performClick()
        compose.waitUntil(5_000) { overlayHidden() }

        // Leaving full screen restores the bars and the overlay.
        compose.onNodeWithTag(PlayerTags.SURFACE).performClick()
        compose.waitUntil(5_000) { overlayShown() }
        compose.onNodeWithTag(PlayerTags.FULLSCREEN).performClick()
        compose.waitUntil(5_000) { statusBarsVisible() }
        waitForLabel(PlayerTags.FULLSCREEN, "Tela cheia")
        assertTrue(overlayShown())
        assertEquals(null, tapLabel())

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForTag(GalleryTags.GRID)
        compose.onNodeWithTag(PlayerTags.SCREEN).assertDoesNotExist()
        assertEquals(0, vault.container.videos.activePlayers)
        assertEquals(AudioManager.USE_DEFAULT_STREAM_TYPE, compose.activity.volumeControlStream)
        assertFalse(anyViewKeepsScreenOn(compose.activity.window.decorView))
    }

    @Test fun rotationKeepsThePlayerWithoutSavingTheIdAndLockReleasesIt() {
        val id = seed(seconds = 20)
        open(id)
        compose.waitForTag(PlayerTags.SURFACE, 20_000)
        compose.onNodeWithTag(PlayerTags.FULLSCREEN).performClick()
        compose.waitUntil(5_000) { overlayHidden() }
        compose.onNodeWithTag(PlayerTags.SURFACE).performClick()
        compose.waitUntil(5_000) { overlayShown() }
        compose.waitUntil(10_000) { position() >= "0:02" }
        // Read and hide the overlay before saving state: the test registry ignores the root until it resumes again.
        val before = position()
        compose.onNodeWithTag(PlayerTags.SURFACE).performClick()
        compose.waitUntil(5_000) { overlayHidden() }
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
        // Same player: still one, and the position did not restart.
        assertEquals(1, vault.container.videos.activePlayers)
        // Full screen with the overlay hidden survives rotation.
        assertTrue(overlayHidden())
        assertFalse(statusBarsVisible())
        compose.onNodeWithTag(PlayerTags.SURFACE).performClick()
        compose.waitUntil(5_000) { overlayShown() }
        compose.waitUntil(10_000) { runCatching { position() >= before }.getOrDefault(false) }
        waitForLabel(PlayerTags.FULLSCREEN, "Sair da tela cheia")
        assertEquals(GateState.UNLOCKED, vault.container.vaultAccess.gateState.value)

        compose.onNodeWithTag(PlayerTags.LOCK).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag(PlayerTags.SCREEN)).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(GateState.LOCKED, vault.container.vaultAccess.gateState.value)
        assertEquals(0, vault.container.videos.activePlayers)
        compose.waitUntil(5_000) { statusBarsVisible() }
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
}
