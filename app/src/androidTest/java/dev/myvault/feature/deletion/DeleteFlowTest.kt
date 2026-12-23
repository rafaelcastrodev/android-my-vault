package dev.myvault.feature.deletion

import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.MainActivity
import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultNavTags
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.data.folder.RoomFolderRepository
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameResult
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.feature.folders.FolderContentTags
import dev.myvault.feature.folders.FoldersTags
import dev.myvault.feature.gallery.GalleryTags
import dev.myvault.feature.lock.LockScreenTags
import dev.myvault.feature.video.PlayerTags
import dev.myvault.feature.viewer.ViewerTags
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.VideoFixtures
import dev.myvault.testing.typePin
import dev.myvault.testing.waitForTag
import dev.myvault.testing.waitForText
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID

/** Vault item deletion end to end (ADR 0018) on the disposable test installation: real vault, real files. */
@RunWith(AndroidJUnit4::class)
class DeleteFlowTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(vault).around(compose)
    private var sources: File? = null

    @After fun tearDown() {
        sources?.deleteRecursively()
    }

    private val database get() = checkNotNull(vault.container.session.databaseOrNull()).database

    private fun media() = RoomMediaRepository(database)

    private fun sourceDirectory(): File =
        sources ?: File(compose.activity.noBackupFilesDir, "test-delete-flow-${UUID.randomUUID()}")
            .apply { mkdirs() }
            .also { sources = it }

    /** [count] photos with content and thumbnail objects, the newest last; dates 1 s apart. */
    private fun seed(count: Int): List<MediaItem> {
        compose.waitForTag(StatusStateTags.EMPTY)
        val jpeg = File(sourceDirectory(), "source").apply { MediaFixtures.writeJpeg(this, 640, 480, 7) }
        return runBlocking {
            val container = vault.container
            val store = container.objectStore
            val cipher = checkNotNull(container.session.withKeys { it.objectCipher })
            (0 until count).map { index ->
                store.reserve(ObjectKind.CONTENT).use { content ->
                    store.reserve(ObjectKind.THUMBNAIL).use { thumbnail ->
                        jpeg.inputStream().use { store.write(content, cipher, jpeg.length(), it) }
                        jpeg.inputStream().use { store.write(thumbnail, cipher, jpeg.length(), it) }
                        media().add(
                            NewMediaItem(
                                folderId = null,
                                objectName = content.name,
                                thumbnailName = thumbnail.name,
                                contentSha256 = null,
                                mimeType = "image/jpeg",
                                kind = MediaKind.IMAGE,
                                fileSize = jpeg.length(),
                                originalDate = Instant.ofEpochMilli(1_000L * (index + 1)),
                                durationMs = null,
                                width = 640,
                                height = 480,
                                encryptionVersion = 1,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun objectFile(item: MediaItem) = File(VaultTestRule.vaultDirectory(), "objects/${item.objectName}")

    private fun thumbnailFile(item: MediaItem) = File(VaultTestRule.vaultDirectory(), "thumbs/${item.thumbnailName}")

    private fun assertGone(vararg items: MediaItem) =
        runBlocking {
            for (item in items) {
                assertNull(media().get(item.id))
                assertFalse(objectFile(item).exists())
                assertFalse(thumbnailFile(item).exists())
            }
        }

    private fun assertKept(vararg items: MediaItem) =
        runBlocking {
            for (item in items) {
                assertNotNull(media().get(item.id))
                assertTrue(objectFile(item).exists())
                assertTrue(thumbnailFile(item).exists())
            }
        }

    private fun gridTile(id: String) =
        hasTestTag(GalleryTags.media(id)) and hasAnyAncestor(hasTestTag(GalleryTags.GRID))

    private fun waitForNode(matcher: SemanticsMatcher) =
        compose.waitUntil(VaultTestRule.UNLOCK_TIMEOUT_MS) {
            compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }

    private fun waitForNoNode(matcher: SemanticsMatcher) =
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty() }

    private fun chooseInMenu(
        menu: String,
        action: String,
    ) {
        compose.onNodeWithTag(menu).performClick()
        compose.waitForTag(action)
        compose.onNodeWithTag(action).performClick()
    }

    /** The confirmation is a separate window; it must carry FLAG_SECURE (ADR 0009, D1; ADR 0018, D2). */
    private fun assertDialogWindowIsSecure() {
        compose.runOnUiThread {
            val decor = compose.activity.window.decorView
            val dialogs = WindowInspector.getGlobalWindowViews().filter { it !== decor && it.isShown }
            assertTrue("no dialog window", dialogs.isNotEmpty())
            dialogs.forEach { view ->
                val flags = (view.layoutParams as WindowManager.LayoutParams).flags
                assertTrue(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
        }
    }

    @Test
    fun selectionAsksThenDeletesRowsAndFilesIncludingABrokenItem() {
        val items = seed(4)
        runBlocking { database.mediaItemDao().updateStatus(listOf(items[1].id), MediaStatus.ERROR) }
        compose.waitForTag(GalleryTags.media(items[0].id))
        // The tile shows the error icon once the status change reaches the grid.
        compose.waitUntil(10_000) {
            compose
                .onAllNodes(
                    hasTestTag(GalleryTags.BROKEN) and hasAnyAncestor(hasTestTag(GalleryTags.media(items[1].id))),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNodeWithTag(GalleryTags.media(items[0].id)).performTouchInput { longClick() }
        compose.onNodeWithTag(GalleryTags.media(items[1].id)).performClick()
        waitForNode(hasText("2 selecionados"))

        // Cancel keeps everything, including the selection.
        compose.onNodeWithTag(GalleryTags.SELECTION_DELETE).performClick()
        compose.waitForTag(DeleteMediaTags.DIALOG)
        compose.onNode(hasText("Excluir 2 mídias?")).assertExists()
        compose.onNode(hasText("Não é possível desfazer", substring = true)).assertExists()
        compose.onNode(hasText("não garante o apagamento físico", substring = true)).assertExists()
        assertDialogWindowIsSecure()
        compose.onNodeWithTag(DeleteMediaTags.CANCEL).performClick()
        waitForNoNode(hasTestTag(DeleteMediaTags.DIALOG))
        compose.onNode(hasText("2 selecionados")).assertExists()
        assertKept(*items.toTypedArray())

        // Confirm deletes both, clears the selection and updates the grid at once.
        compose.onNodeWithTag(GalleryTags.SELECTION_DELETE).performClick()
        compose.waitForTag(DeleteMediaTags.CONFIRM)
        compose.onNodeWithTag(DeleteMediaTags.CONFIRM).performClick()
        compose.waitForText("2 mídias excluídas.")
        waitForNoNode(hasTestTag(GalleryTags.SELECTION_TITLE))
        waitForNoNode(gridTile(items[0].id))
        waitForNoNode(gridTile(items[1].id))
        assertGone(items[0], items[1])
        assertKept(items[2], items[3])
        waitForNode(gridTile(items[2].id))
    }

    @Test
    fun deletingInsideAFolderUpdatesItsCount() {
        val items = seed(3)
        val folder =
            runBlocking {
                RoomFolderRepository(database)
                    .create((FolderName.parse("Viagem") as FolderNameResult.Valid).name)
                    .also { media().move(listOf(items[0].id, items[1].id), it.id) }
            }
        compose.onNodeWithTag(VaultNavTags.item(TopLevelDestination.FOLDERS)).performClick()
        compose.waitForTag(FoldersTags.folder(folder.id))
        compose.onNodeWithTag(FoldersTags.folder(folder.id)).performClick()
        compose.waitForText("Viagem (2)")
        compose.waitForTag(GalleryTags.media(items[1].id))
        compose.onNodeWithTag(GalleryTags.media(items[1].id)).performTouchInput { longClick() }
        compose.onNodeWithTag(GalleryTags.SELECTION_DELETE).performClick()
        compose.waitForTag(DeleteMediaTags.DIALOG)
        compose.onNode(hasText("Excluir esta mídia?")).assertExists()
        compose.onNodeWithTag(DeleteMediaTags.CONFIRM).performClick()
        compose.waitForText("1 mídia excluída.")
        compose.waitForText("Viagem (1)")
        compose.onNodeWithTag(FolderContentTags.BACK).assertExists()
        assertGone(items[1])
        assertKept(items[0], items[2])
    }

    @Test
    fun viewerShowsTheNextPhotoThenThePreviousThenCloses() {
        // Newest first: items[2], items[1], items[0].
        val items = seed(3)
        compose.waitForTag(GalleryTags.media(items[1].id))
        compose.onNodeWithTag(GalleryTags.media(items[1].id)).performClick()
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
        compose.onNodeWithTag(ViewerTags.NEXT).assertIsEnabled()

        chooseInMenu(ViewerTags.MENU, ViewerTags.DELETE)
        compose.waitForTag(DeleteMediaTags.DIALOG)
        compose.onNode(hasText("Excluir esta mídia?")).assertExists()
        assertDialogWindowIsSecure()
        compose.onNodeWithTag(DeleteMediaTags.CONFIRM).performClick()
        compose.waitForText("1 mídia excluída.")
        // The next photo (the oldest) is on screen: nothing after it, the newest before it.
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag(ViewerTags.PREVIOUS).assertIsEnabled() }.isSuccess
        }
        compose.onNodeWithTag(ViewerTags.NEXT).assertIsNotEnabled()
        assertGone(items[1])

        // The last of the order was deleted: the previous photo follows.
        chooseInMenu(ViewerTags.MENU, ViewerTags.DELETE)
        compose.waitForTag(DeleteMediaTags.CONFIRM)
        compose.onNodeWithTag(DeleteMediaTags.CONFIRM).performClick()
        compose.waitUntil(20_000) {
            runCatching { assertGone(items[0]) }.isSuccess &&
                runCatching { compose.onNodeWithTag(ViewerTags.PREVIOUS).assertIsNotEnabled() }.isSuccess
        }
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
        compose.onNodeWithTag(ViewerTags.NEXT).assertIsNotEnabled()

        // No photo left: the viewer closes and the grid shows the result.
        chooseInMenu(ViewerTags.MENU, ViewerTags.DELETE)
        compose.waitForTag(DeleteMediaTags.CONFIRM)
        compose.onNodeWithTag(DeleteMediaTags.CONFIRM).performClick()
        compose.waitForTag(StatusStateTags.EMPTY)
        compose.onNodeWithTag(ViewerTags.SCREEN).assertDoesNotExist()
        compose.waitForText("1 mídia excluída.")
        assertGone(*items.toTypedArray())
    }

    @Test
    fun playerReleasesThePlayerAndGoesBack() {
        compose.waitForTag(StatusStateTags.EMPTY)
        val video = VideoFixtures.writeNoiseMp4(File(sourceDirectory(), "video"), 640, 360, 12, 2_000_000)
        val id = runBlocking { VideoFixtures.store(vault.container, video) }
        val file = runBlocking { VideoFixtures.objectFile(vault.container, id) }
        compose.waitForTag(GalleryTags.media(id), 20_000)
        compose.onNodeWithTag(GalleryTags.media(id)).performClick()
        compose.waitForTag(PlayerTags.SURFACE, 20_000)
        compose.waitUntil(10_000) { vault.container.videos.activePlayers == 1 }

        // The controls hide while playing; a tap outside the center shows them again.
        compose.waitUntil(10_000) {
            if (compose.onAllNodes(hasTestTag(PlayerTags.MENU)).fetchSemanticsNodes().isEmpty()) {
                compose.onNodeWithTag(PlayerTags.SURFACE).performTouchInput { click(percentOffset(0.1f, 0.5f)) }
            }
            compose.onAllNodes(hasTestTag(PlayerTags.MENU)).fetchSemanticsNodes().isNotEmpty()
        }
        chooseInMenu(PlayerTags.MENU, PlayerTags.DELETE)
        compose.waitForTag(DeleteMediaTags.DIALOG)
        compose.onNode(hasText("Excluir esta mídia?")).assertExists()
        compose.onNodeWithTag(DeleteMediaTags.CONFIRM).performClick()

        compose.waitForTag(StatusStateTags.EMPTY)
        compose.onNodeWithTag(PlayerTags.SCREEN).assertDoesNotExist()
        compose.waitForText("1 mídia excluída.")
        compose.waitUntil(10_000) { vault.container.videos.activePlayers == 0 }
        runBlocking { assertNull(media().get(id)) }
        assertFalse(file.exists())
    }

    @Test
    fun lockDiscardsTheConfirmationAndTheSelection() {
        val items = seed(2)
        compose.waitForTag(GalleryTags.media(items[0].id))
        compose.onNodeWithTag(GalleryTags.media(items[0].id)).performTouchInput { longClick() }
        compose.onNodeWithTag(GalleryTags.SELECTION_DELETE).performClick()
        compose.waitForTag(DeleteMediaTags.DIALOG)

        compose.runOnUiThread { vault.container.vaultAccess.lock() }
        compose.waitForTag(LockScreenTags.ROOT)
        compose.onNodeWithTag(DeleteMediaTags.DIALOG).assertDoesNotExist()
        compose.typePin(VaultTestRule.PIN)

        compose.waitForTag(GalleryTags.GRID)
        compose.waitForTag(GalleryTags.media(items[0].id))
        compose.onNodeWithTag(GalleryTags.SELECTION_TITLE).assertDoesNotExist()
        compose.onNodeWithTag(DeleteMediaTags.DIALOG).assertDoesNotExist()
        assertKept(*items.toTypedArray())
        assertEquals(2, runBlocking { media().count(dev.myvault.domain.model.MediaScope.All) })
    }
}
