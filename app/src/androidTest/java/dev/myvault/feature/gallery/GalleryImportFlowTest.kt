package dev.myvault.feature.gallery

import android.net.Uri
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.MainActivity
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.core.designsystem.component.VaultThumbnailTags
import dev.myvault.data.media.ImportResult
import dev.myvault.data.media.ImportState
import dev.myvault.data.media.StartResult
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.waitForTag
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * A real import (ADR 0011) appears in the real gallery grid (ADR 0014)
 * without any manual refresh: the importer's transaction invalidates the
 * paging source through Room's tracker, and the tile loads the encrypted
 * thumbnail through the app's own image loader.
 */
@RunWith(AndroidJUnit4::class)
class GalleryImportFlowTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(vault).around(composeRule)

    private lateinit var sourceDirectory: File

    @Before
    fun setUp() {
        val context = composeRule.activity
        sourceDirectory = File(context.noBackupFilesDir, "test-import-${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        sourceDirectory.deleteRecursively()
    }

    private fun import(file: File): ImportResult {
        val importer = vault.container.importer
        val token = checkNotNull(importer.selectionToken())
        assertEquals(StartResult.STARTED, importer.start(Uri.fromFile(file).toString(), token))
        val finished =
            runBlocking {
                withTimeout(120_000) { importer.state.first { it is ImportState.Finished } as ImportState.Finished }
            }
        importer.dismissResult()
        return finished.result
    }

    private fun awaitLoadedThumbnail(itemId: String) {
        composeRule.waitUntil(LOAD_TIMEOUT_MS) {
            composeRule
                .onAllNodes(
                    hasTestTag(VaultThumbnailTags.LOADED) and hasAnyAncestor(hasTestTag(GalleryTags.media(itemId))),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    @Test
    fun importedPhotoAndVideoAppearInTheGrid() {
        composeRule.waitForTag(StatusStateTags.EMPTY)
        val photo = File(sourceDirectory, "photo").apply { MediaFixtures.writeJpeg(this, 1600, 1200, seed = 9) }
        val clip = File(sourceDirectory, "clip").apply { MediaFixtures.writeMp4(this) }

        val photoId = (import(photo) as ImportResult.Imported).itemId
        composeRule.waitForTag(GalleryTags.media(photoId), LOAD_TIMEOUT_MS)
        awaitLoadedThumbnail(photoId)
        composeRule.onNodeWithTag(StatusStateTags.EMPTY).assertDoesNotExist()

        val videoId = (import(clip) as ImportResult.Imported).itemId
        composeRule.waitForTag(GalleryTags.media(videoId), LOAD_TIMEOUT_MS)
        awaitLoadedThumbnail(videoId)
        composeRule
            .onAllNodes(
                hasTestTag(GalleryTags.VIDEO_BADGE) and hasAnyAncestor(hasTestTag(GalleryTags.media(videoId))),
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            .let { assertEquals(1, it.size) }
        assertEquals(1, composeRule.onAllNodes(hasTestTag(GalleryTags.MONTH_HEADER)).fetchSemanticsNodes().size)
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 20_000L
    }
}
