package dev.myvault.feature.export

import android.net.Uri
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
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
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.data.media.ImportState
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.data.media.StartResult
import dev.myvault.domain.model.MediaScope
import dev.myvault.feature.folders.FoldersTags
import dev.myvault.feature.gallery.GalleryTags
import dev.myvault.feature.lock.LockScreenTags
import dev.myvault.feature.video.PlayerChrome
import dev.myvault.feature.video.PlayerTags
import dev.myvault.feature.viewer.ViewerTags
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.SharedGalleryRule
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.VideoFixtures
import dev.myvault.testing.typePin
import dev.myvault.testing.waitForTag
import dev.myvault.testing.waitForText
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Export from every screen that offers it (ADR 0021): real vault, real MediaStore. */
@RunWith(AndroidJUnit4::class)
class ExportFlowTest {
    private val shared = SharedGalleryRule()
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(shared).around(vault).around(compose)

    private val sources by lazy {
        File(compose.activity.noBackupFilesDir, "test-export-flow-${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After fun tearDown() {
        sources.deleteRecursively()
    }

    private fun media() = RoomMediaRepository(checkNotNull(vault.container.session.databaseOrNull()).database)

    private fun exists(id: String) = runBlocking { media().get(id) } != null

    /** Imports [count] photos one by one: the last one is the newest. */
    private fun importPhotos(count: Int): List<String> {
        compose.waitForTag(StatusStateTags.EMPTY)
        return List(count) { index ->
            val file = File(sources, "photo$index").apply { MediaFixtures.writeJpeg(this, 640, 480, 60 + index) }
            val importer = vault.container.importer
            val token = checkNotNull(importer.selectionToken())
            assertEquals(StartResult.STARTED, importer.start(Uri.fromFile(file).toString(), token))
            runBlocking {
                withTimeout(60_000) { importer.state.first { it is ImportState.Finished } }
                importer.dismissResult()
                checkNotNull(media().findByContentSha256(MediaFixtures.sha256(file))).id
            }
        }
    }

    private fun choose(
        menu: String,
        action: String,
    ) {
        compose.onNodeWithTag(menu).performClick()
        compose.waitForTag(action)
        assertEveryExtraWindowIsSecure()
        compose.onNodeWithTag(action).performClick()
        compose.waitForTag(ExportTags.CONFIRM_DIALOG)
        assertEveryExtraWindowIsSecure()
    }

    /** Popups and dialogs are separate windows; each must carry FLAG_SECURE (ADR 0009, D1). */
    private fun assertEveryExtraWindowIsSecure() =
        compose.runOnUiThread {
            val decor = compose.activity.window.decorView
            val extra = WindowInspector.getGlobalWindowViews().filter { it !== decor && it.isShown }
            assertTrue("no extra window", extra.isNotEmpty())
            extra.forEach {
                val flags = (it.layoutParams as WindowManager.LayoutParams).flags
                assertTrue(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
        }

    private fun confirmRemoving() {
        compose.onNodeWithTag(ExportTags.REMOVE).performClick()
        compose.onNodeWithTag(ExportTags.REMOVE).assertIsSelected()
        compose.onNodeWithTag(ExportTags.CONFIRM).performClick()
    }

    private fun dismissResult() {
        compose.onNodeWithTag(ExportTags.RESULT_OK).performClick()
        waitForNoTag(ExportTags.RESULT)
    }

    private fun waitForNoTag(tag: String) =
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty() }

    @Test
    fun selectionIsExportedAndKeptByDefault() {
        val ids = importPhotos(3)
        compose.waitForTag(GalleryTags.media(ids[0]))
        compose.onNodeWithTag(GalleryTags.media(ids[0])).performTouchInput { longClick() }
        compose.onNodeWithTag(GalleryTags.media(ids[1])).performClick()
        choose(GalleryTags.SELECTION_MENU, GalleryTags.SELECTION_EXPORT)
        compose.onNode(hasText("Exportar 2 mídias?")).assertExists()
        compose.onNode(hasText("Outros apps poderão vê-las", substring = true)).assertExists()
        compose.onNode(hasText("apps de nuvem podem enviá-las", substring = true)).assertExists()
        compose.onNode(hasText("com a data da exportação", substring = true)).assertExists()
        compose.onNodeWithTag(ExportTags.KEEP).assertIsSelected()
        compose.onNodeWithTag(ExportTags.REMOVE).assertIsNotSelected()

        // Cancel exports nothing and keeps the selection.
        compose.onNodeWithTag(ExportTags.DISMISS).performClick()
        waitForNoTag(ExportTags.CONFIRM_DIALOG)
        compose.onNode(hasText("2 selecionados")).assertExists()
        assertTrue(shared.rows().isEmpty())

        choose(GalleryTags.SELECTION_MENU, GalleryTags.SELECTION_EXPORT)
        compose.onNodeWithTag(ExportTags.CONFIRM).performClick()
        compose.waitForText("2 mídias exportadas para a pasta Exportados da galeria.")
        compose.onNode(hasText("Nada foi removido do Vault.")).assertExists()
        dismissResult()
        waitForNoTag(GalleryTags.SELECTION_TITLE)
        assertEquals(2, shared.visible().size)
        assertTrue(ids.all(::exists))
    }

    @Test
    fun aFolderListingExportsItsSelection() {
        val ids = importPhotos(2)
        compose.onNodeWithTag(VaultNavTags.item(TopLevelDestination.FOLDERS)).performClick()
        compose.waitForTag(FoldersTags.UNFILED)
        compose.onNodeWithTag(FoldersTags.UNFILED).performClick()
        compose.waitForText("Sem pasta (2)")
        compose.waitForTag(GalleryTags.media(ids[1]))
        compose.onNodeWithTag(GalleryTags.media(ids[1])).performTouchInput { longClick() }
        choose(GalleryTags.SELECTION_MENU, GalleryTags.SELECTION_EXPORT)
        confirmRemoving()
        compose.waitForText("1 mídia removida do Vault.")
        dismissResult()
        compose.waitForText("Sem pasta (1)")
        assertEquals(1, shared.visible().size)
        assertNull(runBlocking { media().get(ids[1]) })
    }

    @Test
    fun theViewerMovesOnAfterARemovalAndClosesAfterTheLastPhoto() {
        val ids = importPhotos(2)
        compose.waitForTag(GalleryTags.media(ids[1]))
        compose.onNodeWithTag(GalleryTags.media(ids[1])).performClick()
        compose.waitForTag(ViewerTags.IMAGE)
        choose(ViewerTags.MENU, ViewerTags.EXPORT)
        compose.onNode(hasText("Exportar esta mídia?")).assertExists()
        confirmRemoving()
        compose.waitForText("1 mídia removida do Vault.")
        dismissResult()
        compose.waitForTag(ViewerTags.IMAGE)
        assertTrue(!exists(ids[1]) && exists(ids[0]))

        choose(ViewerTags.MENU, ViewerTags.EXPORT)
        confirmRemoving()
        // The viewer closes; the result stays, because it belongs to the application.
        compose.waitForTag(StatusStateTags.EMPTY)
        waitForNoTag(ViewerTags.SCREEN)
        compose.onNodeWithTag(ExportTags.RESULT).assertExists()
        dismissResult()
        assertEquals(2, shared.visible().size)
    }

    @Test
    fun thePlayerKeepsItsControlsWhileTheMenuIsOpenPausesAndCloses() {
        compose.waitForTag(StatusStateTags.EMPTY)
        val video = VideoFixtures.writeNoiseMp4(File(sources, "video"), 640, 360, 12, 2_000_000)
        val id = runBlocking { VideoFixtures.store(vault.container, video) }
        compose.waitForTag(GalleryTags.media(id))
        compose.onNodeWithTag(GalleryTags.media(id)).performClick()
        compose.waitForTag(PlayerTags.SURFACE)
        compose.waitUntil(10_000) {
            if (compose.onAllNodes(hasTestTag(PlayerTags.MENU)).fetchSemanticsNodes().isEmpty()) {
                compose.onNodeWithTag(PlayerTags.SURFACE).performTouchInput { click(percentOffset(0.1f, 0.5f)) }
            }
            compose.onAllNodes(hasTestTag(PlayerTags.MENU)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(PlayerTags.MENU).performClick()
        compose.waitForTag(PlayerTags.EXPORT)
        Thread.sleep(PlayerChrome.AUTO_HIDE_MS + 1_000)
        compose.onNodeWithTag(PlayerTags.EXPORT).assertExists()
        compose.onNodeWithTag(PlayerTags.EXPORT).performClick()
        compose.waitForTag(ExportTags.CONFIRM_DIALOG)

        // Paused: the controls no longer hide by themselves.
        Thread.sleep(PlayerChrome.AUTO_HIDE_MS + 1_000)
        compose.onNodeWithTag(PlayerTags.MENU).assertExists()

        confirmRemoving()
        compose.waitForText("1 mídia removida do Vault.")
        waitForNoTag(PlayerTags.SCREEN)
        compose.waitUntil(10_000) { vault.container.videos.activePlayers == 0 }
        dismissResult()
        compose.waitForTag(StatusStateTags.EMPTY)
        assertEquals("video/mp4", shared.visible().single().mimeType)
    }

    @Test
    fun aLockDropsTheConfirmationAndKeepsAFinishedResult() {
        val ids = importPhotos(1)
        compose.waitForTag(GalleryTags.media(ids[0]))
        compose.onNodeWithTag(GalleryTags.media(ids[0])).performTouchInput { longClick() }
        choose(GalleryTags.SELECTION_MENU, GalleryTags.SELECTION_EXPORT)
        lockAndUnlock()
        compose.waitForTag(GalleryTags.media(ids[0]))
        compose.onNodeWithTag(ExportTags.CONFIRM_DIALOG).assertDoesNotExist()
        compose.onNodeWithTag(GalleryTags.SELECTION_TITLE).assertDoesNotExist()
        assertTrue(shared.rows().isEmpty())

        compose.onNodeWithTag(GalleryTags.media(ids[0])).performTouchInput { longClick() }
        choose(GalleryTags.SELECTION_MENU, GalleryTags.SELECTION_EXPORT)
        compose.onNodeWithTag(ExportTags.CONFIRM).performClick()
        compose.waitForTag(ExportTags.RESULT)
        lockAndUnlock()
        compose.waitForTag(ExportTags.RESULT)
        compose.onNode(hasText("1 mídia exportada para a pasta Exportados da galeria.")).assertExists()
        dismissResult()
        assertNotNull(runBlocking { media().get(ids[0]) })
        assertEquals(1, runBlocking { media().count(MediaScope.All) })
    }

    private fun lockAndUnlock() {
        compose.runOnUiThread { vault.container.vaultAccess.lock() }
        compose.waitForTag(LockScreenTags.ROOT)
        compose.onNodeWithTag(ExportTags.RESULT).assertDoesNotExist()
        compose.typePin(VaultTestRule.PIN)
        compose.waitForTag(GalleryTags.GRID)
    }
}
