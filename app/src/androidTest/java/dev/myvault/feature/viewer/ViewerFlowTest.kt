package dev.myvault.feature.viewer

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Parcel
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.MainActivity
import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultNavTags
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.core.session.GateState
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.feature.gallery.GalleryTags
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.waitForTag
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID

/** Real encrypted photo -> gallery -> entry-owned viewer, on the disposable test installation. */
@RunWith(AndroidJUnit4::class)
class ViewerFlowTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(vault).around(compose)
    private var sources: File? = null

    @After fun tearDown() {
        compose.runOnUiThread { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        sources?.deleteRecursively()
    }

    private fun seed(): List<String> {
        compose.waitForTag(StatusStateTags.EMPTY)
        val directory =
            File(
                compose.activity.noBackupFilesDir,
                "test-viewer-flow-${UUID.randomUUID()}",
            ).apply { mkdirs() }
        sources = directory
        val jpeg = File(directory, "source").apply { MediaFixtures.writeJpeg(this, 1600, 1200, 31) }
        return runBlocking {
            val container = vault.container
            val cipher = checkNotNull(container.session.withKeys { it.objectCipher })
            val repository = RoomMediaRepository(checkNotNull(container.session.databaseOrNull()).database)
            (0..2).map { index ->
                container.objectStore.reserve(ObjectKind.CONTENT).use { reservation ->
                    jpeg.inputStream().use { container.objectStore.write(reservation, cipher, jpeg.length(), it) }
                    repository
                        .add(
                            NewMediaItem(
                                folderId = null,
                                objectName = reservation.name,
                                thumbnailName = null,
                                contentSha256 = null,
                                mimeType = if (index == 1) "video/mp4" else "image/jpeg",
                                kind = if (index == 1) MediaKind.VIDEO else MediaKind.IMAGE,
                                fileSize = jpeg.length(),
                                originalDate = Instant.ofEpochMilli(1000L * index),
                                durationMs = null,
                                width = 1600,
                                height = 1200,
                                encryptionVersion = 1,
                            ),
                        ).id
                }
            }
        }
    }

    private fun open(id: String) {
        compose.waitForTag(GalleryTags.media(id), 20_000)
        compose.onNodeWithTag(GalleryTags.media(id)).performClick()
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
    }

    @Test fun swipesSkipVideoZoomPansAndButtonsRemainAccessible() {
        val ids = seed()
        open(ids[2])
        compose.onNodeWithTag(VaultNavTags.item(TopLevelDestination.GALLERY)).assertDoesNotExist()
        compose.onNodeWithTag(ViewerTags.PREVIOUS).assertIsNotEnabled()
        compose.onNodeWithTag(ViewerTags.IMAGE).performTouchInput { swipeLeft() }
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
        compose.onNodeWithTag(ViewerTags.NEXT).assertIsNotEnabled()
        compose.onNodeWithTag(ViewerTags.IMAGE).performTouchInput { swipeRight() }
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
        compose.onNodeWithTag(ViewerTags.PREVIOUS).assertIsNotEnabled()
        compose.onNodeWithTag(ViewerTags.IMAGE).performTouchInput {
            pinch(
                center - Offset(40f, 0f),
                center + Offset(40f, 0f),
                center - Offset(160f, 0f),
                center + Offset(160f, 0f),
            )
        }
        val zoom =
            compose
                .onNodeWithTag(
                    ViewerTags.IMAGE,
                ).fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription]
        assertFalse(zoom == "Zoom de 100%")
        compose.onNodeWithTag(ViewerTags.IMAGE).performTouchInput { swipeLeft() }
        compose.onNodeWithTag(ViewerTags.PREVIOUS).assertIsNotEnabled() // Zoomed drag pans, never navigates.
        compose.onNodeWithTag(ViewerTags.NEXT).performClick()
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
        assertEquals(
            "Zoom de 100%",
            compose.onNodeWithTag(ViewerTags.IMAGE).fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )
        compose.onNodeWithTag(ViewerTags.CLOSE).performClick()
        compose.waitForTag(GalleryTags.GRID)
    }

    @Test fun corruptPhotoCanBeRetriedAndDoesNotPreventClosingOrNavigation() {
        val ids = seed()
        val item =
            runBlocking {
                RoomMediaRepository(checkNotNull(vault.container.session.databaseOrNull()).database).get(ids[2])!!
            }
        val objectFile = File(VaultTestRule.vaultDirectory(), "objects/${item.objectName}")
        val encrypted = objectFile.readBytes()
        objectFile.writeBytes(byteArrayOf(0, 0, 0, 0))
        compose.waitForTag(GalleryTags.media(ids[2]), 20_000)
        compose.onNodeWithTag(GalleryTags.media(ids[2])).performClick()
        compose.waitForTag(StatusStateTags.ERROR, 20_000)
        objectFile.writeBytes(encrypted)
        compose.onNodeWithText("Tentar novamente").performClick()
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
        compose.onNodeWithTag(ViewerTags.NEXT).performClick()
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
        compose.onNodeWithTag(ViewerTags.NEXT).assertIsNotEnabled()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForTag(GalleryTags.GRID)
        compose.onNodeWithTag(ViewerTags.SCREEN).assertDoesNotExist()
    }

    @Test fun rotationPreservesSessionAndPhotoWithoutSavingPrivateIdsAndLockClosesViewer() {
        val ids = seed()
        open(ids[2])
        compose.onNodeWithTag(ViewerTags.NEXT).performClick()
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
        compose.onNodeWithTag(ViewerTags.NEXT).assertIsNotEnabled()
        val saved = Bundle()
        compose.runOnUiThread {
            InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(compose.activity, saved)
        }
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(saved)
            val bytes = parcel.marshall()
            for (id in ids) {
                assertFalse(bytes.toString(Charsets.UTF_8).contains(id))
                assertFalse(bytes.toString(Charsets.UTF_16LE).contains(id))
            }
        } finally {
            parcel.recycle()
        }
        compose.runOnUiThread { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        compose.waitUntil(10_000) {
            compose.activity.resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
        compose.onNodeWithTag(ViewerTags.NEXT).assertIsNotEnabled()
        assertEquals(GateState.UNLOCKED, vault.container.vaultAccess.gateState.value)
        compose.runOnUiThread { vault.container.vaultAccess.lock() }
        compose.waitUntil(10_000) {
            compose
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasTestTag(ViewerTags.SCREEN),
                ).fetchSemanticsNodes()
                .isEmpty()
        }
        assertEquals(GateState.LOCKED, vault.container.vaultAccess.gateState.value)
    }
}
