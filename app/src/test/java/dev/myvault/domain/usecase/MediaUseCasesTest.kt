package dev.myvault.domain.usecase

import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.data.media.RecordingMediaFiles
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameResult
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.repository.MediaFiles
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaUseCasesTest {
    private val folders = FakeFolderRepository()
    private val media = FakeMediaRepository(folders)
    private val add = AddMediaItemUseCase(media)
    private val files = RecordingMediaFiles()
    private val delete = DeleteMediaUseCase(media, files)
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
    fun deletesRowsThenTheirContentAndThumbnailFiles() =
        runTest {
            val item = add(newItem())
            val other = add(newItem())
            val result = delete(listOf(item.id))
            assertEquals(DeleteMediaResult(setOf(item.id), filesPending = false), result)
            assertNull(media.items[item.id])
            assertEquals(listOf(item.objectName), files.removedContent)
            assertEquals(listOf(item.thumbnailName), files.removedThumbnails)
            // The other item and its files are untouched.
            assertEquals(other, media.items[other.id])
            assertEquals(DeleteMediaResult(emptySet(), filesPending = false), delete(listOf(item.id)))
        }

    @Test
    fun filesAreRemovedOnlyAfterTheRowsAreGone() =
        runTest {
            val items = List(3) { add(newItem()) }
            val seen = mutableListOf<Boolean>()
            val checking =
                object : MediaFiles {
                    override fun deleteContent(objectName: String): Boolean {
                        seen += media.items.values.none { it.objectName == objectName }
                        return true
                    }

                    override fun deleteThumbnail(thumbnailName: String): Boolean {
                        seen += media.items.values.none { it.thumbnailName == thumbnailName }
                        return true
                    }
                }
            DeleteMediaUseCase(media, checking)(items.map { it.id })
            assertEquals(List(6) { true }, seen)
            assertEquals(1, media.deleteCalls.size)
        }

    @Test
    fun databaseFailureDeletesNothing() =
        runTest {
            val item = add(newItem())
            media.deleteFailure = IllegalStateException("database closed")
            assertTrue(runCatching { delete(listOf(item.id)) }.exceptionOrNull() is IllegalStateException)
            assertEquals(item, media.items[item.id])
            assertTrue(files.events.isEmpty())
        }

    @Test
    fun unlinkFailureIsReportedAndTheOtherFilesAreStillRemoved() =
        runTest {
            val a = add(newItem())
            val b = add(newItem(MediaKind.VIDEO))
            files.failing = setOf(a.objectName)
            val result = delete(listOf(a.id, b.id))
            assertEquals(setOf(a.id, b.id), result.deletedIds)
            assertTrue(result.filesPending)
            assertEquals(listOf(b.objectName), files.removedContent)
            assertEquals(listOf(a.thumbnailName, b.thumbnailName), files.removedThumbnails)
            assertTrue(media.items.isEmpty())
        }

    @Test
    fun itemWithoutThumbnailRemovesOnlyItsContent() =
        runTest {
            val bare =
                media.add(
                    NewMediaItem(
                        folderId = null,
                        objectName = ObjectNameGenerator().next(),
                        thumbnailName = null,
                        contentSha256 = null,
                        mimeType = "image/png",
                        kind = MediaKind.IMAGE,
                        fileSize = 10,
                        originalDate = null,
                        durationMs = null,
                        width = null,
                        height = null,
                        encryptionVersion = 1,
                    ),
                )
            assertEquals(DeleteMediaResult(setOf(bare.id), filesPending = false), delete(listOf(bare.id)))
            assertEquals(listOf("content:${bare.objectName}"), files.events)
        }

    @Test
    fun moreThanFiveHundredIdsAreDeletedInOneCall() =
        runTest {
            val items = List(1_200) { add(newItem()) }
            val result = delete(items.map { it.id })
            assertEquals(1_200, result.count)
            assertEquals(1, media.deleteCalls.size)
            assertEquals(1_200, files.removedContent.size)
            assertEquals(1_200, files.removedThumbnails.size)
        }

    @Test
    fun emptySelectionTouchesNothing() =
        runTest {
            assertEquals(DeleteMediaResult(emptySet(), filesPending = false), delete(emptyList()))
            assertTrue(media.deleteCalls.isEmpty())
        }

    @Test
    fun cancellationDuringTheFileStepStillRemovesEveryFile() =
        runTest {
            val items = List(3) { add(newItem()) }
            lateinit var job: Job
            val cancelling =
                object : MediaFiles {
                    var calls = 0

                    override fun deleteContent(objectName: String): Boolean {
                        calls++
                        job.cancel()
                        return true
                    }

                    override fun deleteThumbnail(thumbnailName: String): Boolean {
                        calls++
                        return true
                    }
                }
            job = launch { DeleteMediaUseCase(media, cancelling)(items.map { it.id }) }
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(6, cancelling.calls)
            assertTrue(media.items.isEmpty())
        }

    @Test
    fun cancellationBeforeTheStartDeletesNothing() =
        runTest {
            val item = add(newItem())
            val job =
                launch {
                    // Cancelled without suspending: only the use case's own check can stop it.
                    coroutineContext[Job]!!.cancel()
                    delete(listOf(item.id))
                }
            job.join()
            assertEquals(item, media.items[item.id])
            assertTrue(media.deleteCalls.isEmpty())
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
