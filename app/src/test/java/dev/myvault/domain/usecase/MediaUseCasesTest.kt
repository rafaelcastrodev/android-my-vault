package dev.myvault.domain.usecase

import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameResult
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.NewMediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaUseCasesTest {
    private val folders = FakeFolderRepository()
    private val media = FakeMediaRepository(folders)
    private val add = AddMediaItemUseCase(media)
    private val remove = RemoveMediaItemUseCase(media)
    private val move = MoveMediaUseCase(media)

    private fun newItem(kind: MediaKind = MediaKind.IMAGE) =
        NewMediaItem(
            folderId = null,
            mimeType = if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4",
            kind = kind,
            fileSize = 1024,
            originalDate = null,
            durationMs = if (kind == MediaKind.VIDEO) 5_000 else null,
            width = 100,
            height = 100,
            encryptionVersion = 1,
            objectName = ObjectNameGenerator().next(),
            thumbnailName = ObjectNameGenerator().next(),
            contentSha256 = null,
        )

    private suspend fun folder(name: String) = folders.create((FolderName.parse(name) as FolderNameResult.Valid).name)

    @Test
    fun addsAndRemovesItems() =
        runTest {
            val item = add(newItem())
            assertEquals(item, media.items[item.id])
            assertTrue(remove(item.id))
            assertNull(media.items[item.id])
            assertFalse(remove(item.id))
        }

    @Test
    fun movesSeveralItemsWithoutDuplicating() =
        runTest {
            val target = folder("Destino")
            val a = add(newItem())
            val b = add(newItem(MediaKind.VIDEO))
            assertEquals(MoveMediaResult.Moved(2), move(listOf(a.id, b.id), target.id))
            assertEquals(2, media.items.size)
            assertTrue(media.items.values.all { it.folderId == target.id })
        }

    @Test
    fun moveToUnfiledClearsFolder() =
        runTest {
            val target = folder("Destino")
            val a = add(newItem())
            move(listOf(a.id), target.id)
            assertEquals(MoveMediaResult.Moved(1), move(listOf(a.id), null))
            assertNull(media.items.getValue(a.id).folderId)
        }

    @Test
    fun moveToMissingFolderIsReported() =
        runTest {
            val a = add(newItem())
            assertEquals(MoveMediaResult.FolderNotFound, move(listOf(a.id), "missing"))
            assertNull(media.items.getValue(a.id).folderId)
        }

    @Test
    fun emptySelectionDoesNothing() =
        runTest {
            assertEquals(MoveMediaResult.Moved(0), move(emptyList(), null))
            assertEquals(0, media.moveCalls)
        }

    @Test
    fun duplicateIdsAreMovedOnce() =
        runTest {
            val target = folder("Destino")
            val a = add(newItem())
            assertEquals(MoveMediaResult.Moved(1), move(listOf(a.id, a.id), target.id))
        }
}
