package dev.myvault.data.media

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MediaDeleterTest {
    private val events = mutableListOf<String>()
    private val repository = InMemoryMediaRepository().also { it.onWrite = { synchronized(events) { events += "db" } } }
    private val files = RecordingMediaFiles(events)
    private val support = TestDeleter(files = files)
    private val deleter = support.deleter

    private fun seed(count: Int): List<String> =
        List(count) { index ->
            val id = "m%05d".format(index)
            repository.put(media(id, Instant.ofEpochSecond(index.toLong())))
            id
        }.also { events.clear() }

    @Test
    fun deletesTheRowsBeforeAnyFile() =
        runTest {
            val ids = seed(3)
            val result = deleter.delete(repository, ids.toSet())
            assertEquals(MediaDeletionResult.Deleted(3, filesPending = false), result)
            assertEquals("db", events.first())
            assertEquals(1, events.count { it == "db" })
            assertEquals(6, events.count { it.startsWith("content:") || it.startsWith("thumbnail:") })
            assertTrue(repository.ordered().isEmpty())
            assertEquals(listOf(ids.toSet()), support.evicted)
            assertEquals(0, support.pendingRequests)
            assertEquals(0, support.gate.held)
        }

    @Test
    fun unlinkFailureRearmsOrphanMaintenance() =
        runTest {
            val ids = seed(2)
            files.failing = setOf("t${ids[1]}")
            val result = deleter.delete(repository, ids.toSet())
            assertEquals(MediaDeletionResult.Deleted(2, filesPending = true), result)
            assertEquals(1, support.pendingRequests)
            // The rows stay deleted: never a row pointing to a missing object.
            assertTrue(repository.ordered().isEmpty())
            assertEquals(listOf("o${ids[0]}", "o${ids[1]}"), files.removedContent)
        }

    @Test
    fun databaseFailureChangesNothing() =
        runTest {
            val ids = seed(2)
            repository.deleteFailure = IllegalStateException("database closed")
            assertEquals(MediaDeletionResult.Failed, deleter.delete(repository, ids.toSet()))
            assertEquals(2, repository.ordered().size)
            assertTrue(events.isEmpty())
            assertTrue(support.evicted.isEmpty())
            assertEquals(0, support.pendingRequests)
            assertEquals(0, support.gate.held)
        }

    @Test
    fun refusedWhileTheImporterIsNotIdle() =
        runTest {
            val ids = seed(1)
            support.gate.idle = false
            assertEquals(MediaDeletionResult.ImportBusy, deleter.delete(repository, ids.toSet()))
            assertEquals(1, repository.ordered().size)
            assertTrue(repository.deletes.isEmpty())
            assertTrue(events.isEmpty())
        }

    @Test
    fun holdsTheImporterForTheWholeDeletion() =
        runTest {
            val ids = seed(2)
            val heldDuringUnlink = mutableListOf<Int>()
            val observing =
                MediaDeleter(
                    imports = support.gate,
                    files =
                        object : dev.myvault.domain.repository.MediaFiles {
                            override fun deleteContent(objectName: String): Boolean {
                                heldDuringUnlink += support.gate.held
                                return true
                            }

                            override fun deleteThumbnail(thumbnailName: String): Boolean = true
                        },
                    onFilesPending = {},
                    evictThumbnails = {},
                )
            observing.delete(repository, ids.toSet())
            assertEquals(listOf(1, 1), heldDuringUnlink)
            assertEquals(0, support.gate.held)
        }

    @Test
    fun moreThanFiveHundredItemsInOneDeletion() =
        runTest {
            val ids = seed(1_200)
            val result = deleter.delete(repository, ids.toSet())
            assertEquals(MediaDeletionResult.Deleted(1_200, filesPending = false), result)
            assertEquals(1, repository.deletes.size)
            assertEquals(1_200, files.removedContent.size)
            assertEquals(1_200, files.removedThumbnails.size)
            assertEquals(1_200, support.evicted.single().size)
        }

    @Test
    fun cancellationAfterTheStartStillFinishesTheFollowUps() =
        runTest {
            val ids = seed(2)
            lateinit var job: Job
            files.failing = setOf("o${ids[0]}")
            val cancelling =
                MediaDeleter(
                    imports = support.gate,
                    files =
                        object : dev.myvault.domain.repository.MediaFiles {
                            override fun deleteContent(objectName: String): Boolean {
                                job.cancel()
                                return files.deleteContent(objectName)
                            }

                            override fun deleteThumbnail(thumbnailName: String): Boolean =
                                files.deleteThumbnail(thumbnailName)
                        },
                    onFilesPending = { support.pendingRequests++ },
                    evictThumbnails = { support.evicted += it },
                )
            job = launch { cancelling.delete(repository, ids.toSet()) }
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(1, support.pendingRequests)
            assertEquals(listOf(ids.toSet()), support.evicted)
            assertEquals(2, files.removedThumbnails.size)
            assertEquals(0, support.gate.held)
        }

    @Test
    fun emptySelectionDoesNotTouchTheImporter() =
        runTest {
            assertEquals(MediaDeletionResult.Deleted(0, filesPending = false), deleter.delete(repository, emptySet()))
            assertEquals(0, support.gate.taken)
        }
}
