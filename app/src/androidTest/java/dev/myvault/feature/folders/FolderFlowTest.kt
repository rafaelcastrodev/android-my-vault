package dev.myvault.feature.folders

import android.os.Bundle
import android.os.Parcel
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.MainActivity
import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultNavTags
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.core.session.GateState
import dev.myvault.data.folder.RoomFolderRepository
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameResult
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.feature.gallery.GalleryTags
import dev.myvault.feature.lock.LockScreenTags
import dev.myvault.feature.viewer.ViewerTags
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.typePin
import dev.myvault.testing.waitForTag
import dev.myvault.testing.waitForText
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID

/** Folders end to end on the disposable test installation (ADR 0017): real vault, real encrypted photos. */
@RunWith(AndroidJUnit4::class)
class FolderFlowTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(vault).around(compose)
    private var sources: File? = null

    @After fun tearDown() {
        sources?.deleteRecursively()
    }

    private val database get() = checkNotNull(vault.container.session.databaseOrNull()).database

    private fun media() = RoomMediaRepository(database)

    private fun folders() = RoomFolderRepository(database)

    /** [count] photos, the newest last; dates 1 s apart. */
    private fun seed(count: Int): List<String> {
        compose.waitForTag(StatusStateTags.EMPTY)
        val directory =
            File(compose.activity.noBackupFilesDir, "test-folder-flow-${UUID.randomUUID()}").apply { mkdirs() }
        sources = directory
        val jpeg = File(directory, "source").apply { MediaFixtures.writeJpeg(this, 640, 480, 7) }
        return runBlocking {
            val container = vault.container
            val cipher = checkNotNull(container.session.withKeys { it.objectCipher })
            (0 until count).map { index ->
                container.objectStore.reserve(ObjectKind.CONTENT).use { reservation ->
                    jpeg.inputStream().use { container.objectStore.write(reservation, cipher, jpeg.length(), it) }
                    media()
                        .add(
                            NewMediaItem(
                                folderId = null,
                                objectName = reservation.name,
                                thumbnailName = null,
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
                        ).id
                }
            }
        }
    }

    private fun createFolder(text: String): Folder =
        runBlocking { folders().create((FolderName.parse(text) as FolderNameResult.Valid).name) }

    private fun tab(destination: TopLevelDestination) {
        compose.onNodeWithTag(VaultNavTags.item(destination)).performClick()
    }

    private fun waitForNode(matcher: SemanticsMatcher) =
        compose.waitUntil(
            VaultTestRule.UNLOCK_TIMEOUT_MS,
        ) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForNoTag(tag: String) =
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty() }

    private fun savedStateBytes(): ByteArray {
        val saved = Bundle()
        compose.runOnUiThread {
            InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(compose.activity, saved)
        }
        // Saving marks the lifecycle CREATED and the test only sees resumed roots: pause and resume (no stop, no lock).
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(saved)
            return parcel.marshall()
        } finally {
            parcel.recycle()
        }
    }

    private fun assertNotSaved(
        bytes: ByteArray,
        vararg secrets: String,
    ) {
        for (secret in secrets) {
            assertFalse(secret, bytes.toString(Charsets.UTF_8).contains(secret))
            assertFalse(secret, bytes.toString(Charsets.UTF_16LE).contains(secret))
        }
    }

    @Test
    fun createSelectMoveOpenRenameAndDelete() {
        val ids = seed(3)

        // Create.
        tab(TopLevelDestination.FOLDERS)
        compose.waitForTag(FoldersTags.UNFILED)
        compose.onNodeWithTag(FoldersTags.EMPTY_HINT).assertExists()
        compose.onNodeWithTag(FoldersTags.CREATE).performClick()
        compose.waitForTag(FolderDialogTags.NAME_FIELD)
        compose.onNodeWithTag(FolderDialogTags.NAME_FIELD).performTextInput("Viagem")
        compose.onNodeWithTag(FolderDialogTags.NAME_CONFIRM).performClick()
        waitForNode(hasText("Viagem"))
        waitForNode(hasText("Nenhum item"))
        val folder = runBlocking { folders().listPage(10).items.single() }

        // Select two items in "Todas as mídias" and move them.
        tab(TopLevelDestination.GALLERY)
        compose.waitForTag(GalleryTags.media(ids[0]))
        compose.onNodeWithTag(GalleryTags.media(ids[0])).performTouchInput { longClick() }
        compose.onNodeWithTag(GalleryTags.media(ids[1])).performClick()
        waitForNode(hasText("2 selecionados"))
        compose.onNodeWithTag(GalleryTags.SELECTION_MOVE).performClick()
        compose.waitForTag(MoveSheetTags.folder(folder.id))
        compose.onNodeWithTag(MoveSheetTags.folder(folder.id)).performClick()
        compose.waitForText("2 itens movidos para Viagem.")
        waitForNoTag(GalleryTags.SELECTION_TITLE)
        runBlocking {
            assertEquals(folder.id, media().get(ids[0])?.folderId)
            assertEquals(folder.id, media().get(ids[1])?.folderId)
            assertNull(media().get(ids[2])?.folderId)
        }

        // The folder list shows the counts; open the folder.
        tab(TopLevelDestination.FOLDERS)
        waitForNode(hasText("2 itens"))
        waitForNode(hasTestTag(FoldersTags.UNFILED) and hasText("1 item"))
        compose.onNodeWithTag(FoldersTags.folder(folder.id)).performClick()
        compose.waitForText("Viagem (2)")
        compose.waitForTag(GalleryTags.media(ids[0]))
        compose.onNodeWithTag(GalleryTags.media(ids[2])).assertDoesNotExist()

        // Rename from the top bar; the typed text never reaches saved state.
        compose.onNodeWithTag(FolderContentTags.MENU).performClick()
        compose.waitForTag(FoldersTags.RENAME)
        compose.onNodeWithTag(FoldersTags.RENAME).performClick()
        compose.waitForTag(FolderDialogTags.NAME_FIELD)
        compose.onNodeWithTag(FolderDialogTags.NAME_FIELD).performTextReplacement("Segredo7731")
        assertNotSaved(savedStateBytes(), "Segredo7731", "Viagem", folder.id, *ids.toTypedArray())
        compose.onNodeWithTag(FolderDialogTags.NAME_FIELD).performTextReplacement("Férias")
        compose.onNodeWithTag(FolderDialogTags.NAME_CONFIRM).performClick()
        compose.waitForText("Férias (2)")
        assertEquals("Férias", runBlocking { folders().get(folder.id)?.name?.value })

        // Delete from inside: confirmation with the count, items back to "Sem pasta", route closes.
        compose.onNodeWithTag(FolderContentTags.MENU).performClick()
        compose.waitForTag(FoldersTags.DELETE)
        compose.onNodeWithTag(FoldersTags.DELETE).performClick()
        compose.waitForTag(FolderDialogTags.DELETE_DIALOG)
        waitForNode(hasText("2 itens voltarão para Sem pasta. Nenhuma mídia será excluída."))
        compose.onNodeWithTag(FolderDialogTags.DELETE_CONFIRM).performClick()
        compose.waitForTag(FoldersTags.UNFILED)
        waitForNoTag(FolderContentTags.MENU)
        waitForNode(hasTestTag(FoldersTags.UNFILED) and hasText("3 itens"))
        compose.waitForTag(FoldersTags.EMPTY_HINT)
        runBlocking {
            assertNull(folders().get(folder.id))
            assertEquals(3, media().count(MediaScope.Unfiled))
        }
    }

    @Test
    fun moveFromTheViewerKeepsThePhotoAndFolderViewersStayInScope() {
        val ids = seed(3)
        val folder = createFolder("Fotos")

        compose.waitForTag(GalleryTags.media(ids[2]))
        compose.onNodeWithTag(GalleryTags.media(ids[2])).performClick()
        compose.waitForTag(ViewerTags.IMAGE)
        compose.onNodeWithTag(ViewerTags.MENU).performClick()
        compose.waitForTag(ViewerTags.MOVE)
        compose.onNodeWithTag(ViewerTags.MOVE).performClick()
        compose.waitForTag(MoveSheetTags.folder(folder.id))
        compose.onNodeWithTag(MoveSheetTags.folder(folder.id)).performClick()
        compose.waitForText("1 item movido para Fotos.")
        waitForNoTag(MoveSheetTags.SHEET)
        compose.onNodeWithTag(ViewerTags.IMAGE).assertExists()
        assertEquals(folder.id, runBlocking { media().get(ids[2])?.folderId })
        compose.onNodeWithTag(ViewerTags.CLOSE).performClick()
        compose.waitForTag(GalleryTags.GRID)

        // "Sem pasta": the newest unfiled photo has no previous one there (in "Todas as mídias" it would).
        tab(TopLevelDestination.FOLDERS)
        compose.waitForTag(FoldersTags.UNFILED)
        compose.onNodeWithTag(FoldersTags.UNFILED).performClick()
        compose.waitForText("Sem pasta (2)")
        compose.waitForTag(GalleryTags.media(ids[1]))
        compose.onNodeWithTag(GalleryTags.media(ids[1])).performClick()
        compose.waitForTag(ViewerTags.IMAGE)
        compose.onNodeWithTag(ViewerTags.PREVIOUS).assertIsNotEnabled()
        compose.onNodeWithTag(ViewerTags.NEXT).assertIsEnabled()
        compose.onNodeWithTag(ViewerTags.NEXT).performClick()
        compose.waitForTag(ViewerTags.IMAGE)
        compose.onNodeWithTag(ViewerTags.NEXT).assertIsNotEnabled()
        compose.onNodeWithTag(ViewerTags.CLOSE).performClick()
        compose.waitForTag(FolderContentTags.BACK)
        compose.onNodeWithTag(FolderContentTags.BACK).performClick()

        // The folder holds one photo: no neighbours at all.
        compose.waitForTag(FoldersTags.folder(folder.id))
        compose.onNodeWithTag(FoldersTags.folder(folder.id)).performClick()
        compose.waitForText("Fotos (1)")
        compose.waitForTag(GalleryTags.media(ids[2]))
        compose.onNodeWithTag(GalleryTags.media(ids[2])).performClick()
        compose.waitForTag(ViewerTags.IMAGE)
        compose.onNodeWithTag(ViewerTags.PREVIOUS).assertIsNotEnabled()
        compose.onNodeWithTag(ViewerTags.NEXT).assertIsNotEnabled()
    }

    @Test
    fun lockDiscardsTheSelectionTheSheetAndTheFolderRoute() {
        val ids = seed(2)
        tab(TopLevelDestination.FOLDERS)
        compose.waitForTag(FoldersTags.UNFILED)
        compose.onNodeWithTag(FoldersTags.UNFILED).performClick()
        compose.waitForTag(GalleryTags.media(ids[0]))
        compose.onNodeWithTag(GalleryTags.media(ids[0])).performTouchInput { longClick() }
        compose.onNodeWithTag(GalleryTags.SELECTION_MOVE).performClick()
        compose.waitForTag(MoveSheetTags.SHEET)

        compose.runOnUiThread { vault.container.vaultAccess.lock() }
        compose.waitForTag(LockScreenTags.ROOT)
        assertEquals(GateState.LOCKED, vault.container.vaultAccess.gateState.value)
        compose.onNodeWithTag(MoveSheetTags.SHEET).assertDoesNotExist()
        compose.typePin(VaultTestRule.PIN)

        compose.waitForTag(GalleryTags.GRID)
        compose.onNodeWithTag(GalleryTags.SELECTION_TITLE).assertDoesNotExist()
        compose.onNodeWithTag(MoveSheetTags.SHEET).assertDoesNotExist()
        compose.onNodeWithTag(FolderContentTags.BACK).assertDoesNotExist()
        compose
            .onNode(
                hasTestTag(GalleryTags.media(ids[0])) and hasAnyAncestor(hasTestTag(GalleryTags.GRID)),
            ).assertExists()
    }
}
