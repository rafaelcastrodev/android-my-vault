package dev.myvault.data.media

import android.util.Log
import androidx.room3.useWriterConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.database.TestDatabases
import dev.myvault.core.database.VaultDatabaseHandle
import dev.myvault.core.database.queryLong
import dev.myvault.core.storage.ActiveObjectNames
import dev.myvault.core.storage.ErrnoStorageErrorClassifier
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.core.storage.SpacePolicy
import dev.myvault.core.storage.StorageManagerSpaceProbe
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.NewMediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Vault item deletion (ADR 0018) against the real SQLCipher database and the
 * app's file system: rows first in one transaction, then exactly the files of
 * the deleted rows, foreign key on `import_operations`, invalidation of the
 * gallery pager, chunks above 500 ids with rollback, unlink failures left to
 * orphan maintenance and deletions during a maintenance pass.
 */
@RunWith(AndroidJUnit4::class)
class MediaDeletionIntegrationTest {
    private val databases = TestDatabases()
    private lateinit var handle: VaultDatabaseHandle
    private lateinit var media: RoomMediaRepository
    private val root = File(databases.context.noBackupFilesDir, "test-storage-${UUID.randomUUID()}")
    private val layout = VaultStorageLayout(root)
    private val active = ActiveObjectNames()
    private val store =
        VaultObjectStore(
            layout,
            SpacePolicy(StorageManagerSpaceProbe(databases.context, databases.context.noBackupFilesDir)),
            ErrnoStorageErrorClassifier,
            active,
        )
    private var pendingRequests = 0
    private val evicted = mutableListOf<Set<String>>()
    private val deleter =
        MediaDeleter(
            imports = { AutoCloseable {} },
            files = StoreMediaFiles(store),
            onFilesPending = { pendingRequests++ },
            evictThumbnails = { evicted += it },
        )

    @Before
    fun setUp() {
        handle = databases.open()
        media = RoomMediaRepository(handle.database)
        layout.ensureDirectories()
    }

    @After
    fun tearDown() {
        databases.cleanUp()
        root.deleteRecursively()
    }

    private suspend fun add(withFiles: Boolean = true): MediaItem {
        val item =
            media.add(
                NewMediaItem(
                    folderId = null,
                    mimeType = "image/jpeg",
                    kind = MediaKind.IMAGE,
                    fileSize = 3,
                    originalDate = null,
                    durationMs = null,
                    width = null,
                    height = null,
                    encryptionVersion = 1,
                    objectName = ObjectNameGenerator().next(),
                    thumbnailName = ObjectNameGenerator().next(),
                    contentSha256 = null,
                ),
            )
        if (withFiles) {
            layout.objectFile(ObjectKind.CONTENT, item.objectName).writeBytes(byteArrayOf(1, 2, 3))
            layout.objectFile(ObjectKind.THUMBNAIL, item.thumbnailName!!).writeBytes(byteArrayOf(4, 5))
        }
        return item
    }

    private fun contentNames(): Set<String> = layout.objectsDirectory.list()!!.toSet()

    private fun thumbnailNames(): Set<String> = layout.thumbnailsDirectory.list()!!.toSet()

    private fun assertFilesExactly(items: List<MediaItem>) {
        assertEquals(items.map { it.objectName }.toSet(), contentNames())
        assertEquals(items.mapNotNull { it.thumbnailName }.toSet(), thumbnailNames())
    }

    @Test
    fun deletesTheRowsAndOnlyTheirFiles() =
        runBlocking {
            val items = List(10) { add() }
            val imports = RoomImportOperationRepository(handle.database)
            val operation = imports.create("content://provider/deleted")
            listOf(ImportStatus.COPYING, ImportStatus.ENCRYPTING, ImportStatus.VERIFYING).forEach {
                imports.transition(operation.id, it)
            }
            imports.transition(operation.id, ImportStatus.READY_TO_DELETE_ORIGINAL, mediaItemId = items[0].id)
            imports.transition(operation.id, ImportStatus.ORIGINAL_REMAINS)

            val invalidations = Channel<Unit>(Channel.UNLIMITED)
            val watcher =
                launch(Dispatchers.Default) {
                    handle.database.invalidationTracker
                        .createFlow("media_items", emitInitialState = false)
                        .collect { invalidations.send(Unit) }
                }
            // The tracker installs its triggers once the flow is collected.
            delay(500)

            val doomed = items.take(4)
            val result = deleter.delete(media, doomed.map { it.id }.toSet())

            assertEquals(MediaDeletionResult.Deleted(4, filesPending = false), result)
            withTimeout(5_000) { invalidations.receive() }
            watcher.cancel()
            assertEquals(6L, handle.database.queryLong("SELECT COUNT(*) FROM media_items"))
            doomed.forEach { assertNull(media.get(it.id)) }
            assertFilesExactly(items.drop(4))
            assertNull(imports.get(operation.id)!!.mediaItemId)
            assertEquals(ImportStatus.ORIGINAL_REMAINS, imports.get(operation.id)!!.status)
            assertEquals(listOf(doomed.map { it.id }.toSet()), evicted)
            assertEquals(0, pendingRequests)
        }

    @Test
    fun moreThanFiveHundredIdsAreOneTransaction() =
        runBlocking {
            val items = List(1_200) { add(withFiles = it % 100 == 0) }
            val ids = items.map { it.id }
            val withFiles = items.filterIndexed { index, _ -> index % 100 == 0 }

            // A failure in the third chunk (ids 1000..1199) must roll back the first two and touch no file.
            handle.database.useWriterConnection { connection ->
                connection.usePrepared(
                    "CREATE TEMP TRIGGER fail_delete BEFORE DELETE ON media_items " +
                        "WHEN OLD.id = '${ids[1_100]}' BEGIN SELECT RAISE(ABORT, 'test'); END",
                ) { it.step() }
            }
            assertEquals(MediaDeletionResult.Failed, deleter.delete(media, ids.toSet()))
            assertEquals(1_200L, handle.database.queryLong("SELECT COUNT(*) FROM media_items"))
            assertFilesExactly(withFiles)
            assertTrue(evicted.isEmpty())

            handle.database.useWriterConnection { connection ->
                connection.usePrepared("DROP TRIGGER fail_delete") { it.step() }
            }
            val started = System.nanoTime()
            val result = deleter.delete(media, ids.toSet())
            Log.i(TAG, "delete 1200 us=${(System.nanoTime() - started) / 1_000}")
            assertEquals(MediaDeletionResult.Deleted(1_200, filesPending = false), result)
            assertEquals(0L, handle.database.queryLong("SELECT COUNT(*) FROM media_items"))
            assertFilesExactly(emptyList())
        }

    @Test
    fun unlinkFailureKeepsTheRowDeletedAndMaintenanceRemovesTheFileLater() =
        runBlocking {
            val kept = add()
            val doomed = add(withFiles = false)
            layout.objectFile(ObjectKind.CONTENT, doomed.objectName).writeBytes(byteArrayOf(1))
            // A non-empty directory under the thumbnail's name: File.delete fails on it.
            val stubborn = layout.objectFile(ObjectKind.THUMBNAIL, doomed.thumbnailName!!)
            assertTrue(stubborn.mkdir())
            File(stubborn, "child").writeBytes(byteArrayOf(1))

            val result = deleter.delete(media, setOf(doomed.id))

            assertEquals(MediaDeletionResult.Deleted(1, filesPending = true), result)
            assertEquals(1, pendingRequests)
            assertNull(media.get(doomed.id))
            assertFalse(doomed.objectName in contentNames())
            assertTrue(stubborn.exists())

            val report = ObjectReconciler(layout, RoomObjectReferences(handle.database), active).reconcile()
            assertEquals(1, report.invalidDeleted)
            assertFalse(stubborn.exists())
            assertFilesExactly(listOf(kept))
            assertEquals(MediaStatus.READY, media.get(kept.id)!!.status)
        }

    @Test
    fun deletionAfterTheMaintenanceListedTheDirectories() =
        runBlocking {
            val items = List(6) { add() }
            val doomed = items.take(3)
            var deletedDuringPass: MediaDeletionResult? = null
            val real = RoomObjectReferences(handle.database)
            val references =
                object : ObjectReferences by real {
                    override suspend fun referencedNames(
                        kind: ObjectKind,
                        names: List<String>,
                    ): Set<String> {
                        // The directory batch is already listed; the rows go away before the lookup.
                        if (deletedDuringPass == null) {
                            deletedDuringPass = deleter.delete(media, doomed.map { it.id }.toSet())
                        }
                        return real.referencedNames(kind, names)
                    }
                }

            val report = ObjectReconciler(layout, references, active).reconcile()

            assertEquals(MediaDeletionResult.Deleted(3, filesPending = false), deletedDuringPass)
            assertEquals(0, report.markedError)
            assertFilesExactly(items.drop(3))
            items.drop(3).forEach { assertEquals(MediaStatus.READY, media.get(it.id)!!.status) }
            doomed.forEach { assertNull(media.get(it.id)) }
        }

    @Test
    fun deletionWhileTheMaintenanceChecksTheRows() =
        runBlocking {
            val items = List(6) { add() }
            val doomed = items.takeLast(3)
            var deletedDuringPass: MediaDeletionResult? = null
            val real = RoomObjectReferences(handle.database)
            val references =
                object : ObjectReferences by real {
                    override suspend fun rowsAfter(
                        afterId: String,
                        limit: Int,
                    ): List<dev.myvault.core.database.dao.MediaObjectRow> {
                        val rows = real.rowsAfter(afterId, limit)
                        // The pass holds rows that the deletion removes, with their files, before it checks them.
                        if (deletedDuringPass == null) {
                            deletedDuringPass = deleter.delete(media, doomed.map { it.id }.toSet())
                        }
                        return rows
                    }
                }

            ObjectReconciler(layout, references, active).reconcile()

            assertEquals(MediaDeletionResult.Deleted(3, filesPending = false), deletedDuringPass)
            assertFilesExactly(items.dropLast(3))
            // Marking the vanished rows as ERROR changes nothing; the remaining rows stay READY.
            assertEquals(3L, handle.database.queryLong("SELECT COUNT(*) FROM media_items"))
            assertEquals(0L, handle.database.queryLong("SELECT COUNT(*) FROM media_items WHERE status = 'ERROR'"))
        }

    private companion object {
        const val TAG = "VaultDeletionTest"
    }
}
