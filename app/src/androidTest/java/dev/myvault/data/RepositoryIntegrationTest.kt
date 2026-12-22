package dev.myvault.data

import androidx.room3.useWriterConnection
import androidx.room3.withWriteTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.database.TestDatabases
import dev.myvault.core.database.VaultDatabase
import dev.myvault.core.database.entity.ImportOperationEntity
import dev.myvault.core.database.queryLong
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.data.folder.RoomFolderRepository
import dev.myvault.data.media.RoomImportOperationRepository
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.DeletedMedia
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameResult
import dev.myvault.domain.model.ImportErrorCode
import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.repository.DuplicateFolderNameException
import dev.myvault.domain.repository.FolderNotFoundException
import dev.myvault.domain.repository.InvalidImportTransitionException
import dev.myvault.domain.usecase.CreateFolderUseCase
import dev.myvault.domain.usecase.FolderResult
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class RepositoryIntegrationTest {
    private val databases = TestDatabases()
    private lateinit var database: VaultDatabase
    private lateinit var folders: RoomFolderRepository
    private lateinit var media: RoomMediaRepository
    private lateinit var imports: RoomImportOperationRepository
    private val clock = Clock.fixed(Instant.parse("2026-12-17T12:00:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        database = databases.open().database
        folders = RoomFolderRepository(database, clock)
        media = RoomMediaRepository(database, clock)
        imports = RoomImportOperationRepository(database, clock)
    }

    @After
    fun tearDown() = databases.cleanUp()

    private fun name(raw: String) = (FolderName.parse(raw) as FolderNameResult.Valid).name

    private suspend inline fun <reified T : Throwable> assertFailure(block: () -> Unit) {
        val failure = runCatching { block() }.exceptionOrNull()
        assertTrue("expected ${T::class.simpleName}, got $failure", failure is T)
    }

    private suspend fun advanceToVerifying(id: String) {
        listOf(
            ImportStatus.COPYING,
            ImportStatus.ENCRYPTING,
            ImportStatus.VERIFYING,
        ).forEach { imports.transition(id, it) }
    }

    private fun item(
        folderId: String? = null,
        originalDate: Instant? = null,
        kind: MediaKind = MediaKind.IMAGE,
    ) = NewMediaItem(
        folderId = folderId,
        mimeType = if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4",
        kind = kind,
        fileSize = 2048,
        originalDate = originalDate,
        durationMs = if (kind == MediaKind.VIDEO) 1_000 else null,
        width = 640,
        height = 480,
        encryptionVersion = 1,
        objectName = ObjectNameGenerator().next(),
        thumbnailName = ObjectNameGenerator().next(),
        contentSha256 = null,
    )

    // Folders

    @Test
    fun folderCrud() =
        runTest {
            val created = folders.create(name("Viagens"))
            assertEquals(created, folders.get(created.id))

            val renamed = folders.rename(created.id, name("Férias"))
            assertEquals("Férias", folders.get(created.id)!!.name.value)
            assertEquals(created.createdAt, renamed.createdAt)

            assertTrue(folders.delete(created.id))
            assertNull(folders.get(created.id))
            assertFalse(folders.delete(created.id))
        }

    @Test
    fun folderNamesAreUniqueIgnoringCaseAndAccentsCase() =
        runTest {
            folders.create(name("Família"))
            assertFailure<DuplicateFolderNameException> { folders.create(name("FAMÍLIA")) }
            assertEquals(FolderResult.DuplicateName, CreateFolderUseCase(folders)("  família "))
            assertEquals(1L, database.queryLong("SELECT COUNT(*) FROM folders"))
        }

    @Test
    fun renameConflictsAndMissingFolder() =
        runTest {
            folders.create(name("A"))
            val b = folders.create(name("B"))
            assertFailure<DuplicateFolderNameException> { folders.rename(b.id, name("a")) }
            assertFailure<FolderNotFoundException> { folders.rename("missing", name("C")) }
            folders.rename(b.id, name("b"))
            assertEquals("b", folders.get(b.id)!!.name.value)
        }

    @Test
    fun folderListingUsesKeysetPages() =
        runTest {
            listOf("delta", "Alfa", "charlie", "Bravo", "eco").forEach { folders.create(name(it)) }
            val first = folders.listPage(limit = 2)
            assertEquals(listOf("Alfa", "Bravo"), first.items.map { it.name.value })
            val second = folders.listPage(limit = 2, after = first.next)
            assertEquals(listOf("charlie", "delta"), second.items.map { it.name.value })
            val third = folders.listPage(limit = 2, after = second.next)
            assertEquals(listOf("eco"), third.items.map { it.name.value })
            assertNull(third.next)
        }

    // Media

    @Test
    fun mediaCreateGetDelete() =
        runTest {
            val added = media.add(item(originalDate = Instant.parse("2021-05-01T10:00:00.123456Z")))
            assertEquals(added, media.get(added.id))
            assertTrue(ObjectNameGenerator.NAME_PATTERN.matches(added.objectName))
            assertTrue(ObjectNameGenerator.NAME_PATTERN.matches(added.thumbnailName!!))
            assertEquals(Instant.parse("2021-05-01T10:00:00.123Z"), added.sortDate)

            val deleted = media.delete(listOf(added.id))
            assertEquals(listOf(DeletedMedia(added.id, added.objectName, added.thumbnailName)), deleted)
            assertNull(media.get(added.id))
            assertTrue(media.delete(listOf(added.id)).isEmpty())
        }

    @Test
    fun sortDateFallsBackToImportDate() =
        runTest {
            val added = media.add(item(originalDate = null))
            assertEquals(clock.instant(), added.sortDate)
            assertEquals(clock.instant(), media.get(added.id)!!.sortDate)
        }

    @Test
    fun addToMissingFolderFails() =
        runTest {
            assertFailure<FolderNotFoundException> { media.add(item(folderId = "missing")) }
            assertEquals(0L, database.queryLong("SELECT COUNT(*) FROM media_items"))
        }

    @Test
    fun deletingFolderUnfilesItsMedia() =
        runTest {
            val folder = folders.create(name("Temporária"))
            val inFolder = List(3) { media.add(item(folderId = folder.id)) }
            val unfiled = media.add(item())

            assertTrue(folders.delete(folder.id))

            inFolder.forEach { assertNull(media.get(it.id)!!.folderId) }
            assertNotNull(media.get(unfiled.id))
            assertEquals(4L, database.queryLong("SELECT COUNT(*) FROM media_items"))
            assertEquals(4, media.listPage(MediaScope.Unfiled, SortOrder.NEWEST_FIRST, 10).items.size)
        }

    @Test
    fun moveChangesOnlyFolderReference() =
        runTest {
            val source = folders.create(name("Origem"))
            val target = folders.create(name("Destino"))
            val items = List(3) { media.add(item(folderId = source.id)) }

            assertEquals(2, media.move(items.take(2).map { it.id }, target.id))

            assertEquals(3L, database.queryLong("SELECT COUNT(*) FROM media_items"))
            items.take(2).forEach { original ->
                val moved = media.get(original.id)!!
                assertEquals(original.copy(folderId = target.id), moved)
            }
            assertEquals(source.id, media.get(items[2].id)!!.folderId)

            assertEquals(1, media.move(listOf(items[0].id), null))
            assertNull(media.get(items[0].id)!!.folderId)
            assertEquals(3L, database.queryLong("SELECT COUNT(*) FROM media_items"))
        }

    @Test
    fun moveToMissingFolderChangesNothing() =
        runTest {
            val folder = folders.create(name("Atual"))
            val added = media.add(item(folderId = folder.id))
            assertFailure<FolderNotFoundException> { media.move(listOf(added.id), "missing") }
            assertEquals(folder.id, media.get(added.id)!!.folderId)
        }

    @Test
    fun moveHandlesLargeSelections() =
        runTest {
            val target = folders.create(name("Lote"))
            val ids =
                database.withWriteTransaction {
                    List(1_200) { media.add(item()).id }
                }
            assertEquals(1_200, media.move(ids + "unknown-id", target.id))
            assertEquals(1_200L, database.queryLong("SELECT COUNT(*) FROM media_items WHERE folderId IS NOT NULL"))
        }

    @Test
    fun keysetPaginationCoversEveryItemOnceInBothOrders() =
        runTest {
            val folder = folders.create(name("Paginada"))
            val base = Instant.parse("2024-01-01T00:00:00Z")
            // Ten items share each date to exercise the id tie-breaker.
            val added =
                List(50) { index ->
                    val folderId = if (index % 2 == 0) folder.id else null
                    media.add(item(folderId = folderId, originalDate = base.plusSeconds((index / 10).toLong())))
                }

            for (scope in listOf(MediaScope.All, MediaScope.Unfiled, MediaScope.InFolder(folder.id))) {
                val expected =
                    added.filter {
                        when (scope) {
                            MediaScope.All -> true
                            MediaScope.Unfiled -> it.folderId == null
                            is MediaScope.InFolder -> it.folderId == scope.folderId
                        }
                    }
                for (order in SortOrder.entries) {
                    val collected = mutableListOf<String>()
                    var page = media.listPage(scope, order, limit = 7)
                    while (true) {
                        assertTrue(page.items.size <= 7)
                        collected += page.items.map { it.id }
                        val next = page.next ?: break
                        page = media.listPage(scope, order, limit = 7, after = next)
                    }
                    val comparator = compareBy<dev.myvault.domain.model.MediaItem>({ it.sortDate }, { it.id })
                    val ordering = if (order == SortOrder.OLDEST_FIRST) comparator else comparator.reversed()
                    val sorted = expected.sortedWith(ordering)
                    assertEquals("$scope $order", sorted.map { it.id }, collected)
                }
            }
        }

    @Test
    fun pageSizeIsBounded() =
        runTest {
            assertTrue(runCatching { media.listPage(MediaScope.All, SortOrder.NEWEST_FIRST, 0) }.isFailure)
            assertTrue(runCatching { media.listPage(MediaScope.All, SortOrder.NEWEST_FIRST, 201) }.isFailure)
            assertTrue(runCatching { folders.listPage(1_000) }.isFailure)
        }

    // Import operations

    @Test
    fun sourceUriIsClearedOnEveryTerminalStatus() =
        runTest {
            val mediaId = media.add(item()).id

            val failed = imports.create("content://provider/1")
            imports.transition(failed.id, ImportStatus.COPYING)
            val failedEnd =
                imports.transition(failed.id, ImportStatus.FAILED, errorCode = ImportErrorCode("COPY_FAILED"))
            assertNull(failedEnd.sourceUri)
            assertEquals(ImportErrorCode("COPY_FAILED"), imports.get(failed.id)!!.errorCode)

            val completed = imports.create("content://provider/2")
            listOf(ImportStatus.COPYING, ImportStatus.ENCRYPTING, ImportStatus.VERIFYING).forEach {
                assertEquals("content://provider/2", imports.transition(completed.id, it).sourceUri)
            }
            imports.transition(completed.id, ImportStatus.READY_TO_DELETE_ORIGINAL, mediaItemId = mediaId)
            imports.transition(completed.id, ImportStatus.ORIGINAL_DELETE_REQUESTED)
            imports.transition(completed.id, ImportStatus.COMPLETED)
            assertNull(imports.get(completed.id)!!.sourceUri)
            assertEquals(mediaId, imports.get(completed.id)!!.mediaItemId)

            val remains = imports.create("content://provider/3")
            advanceToVerifying(remains.id)
            imports.transition(remains.id, ImportStatus.READY_TO_DELETE_ORIGINAL, mediaItemId = mediaId)
            imports.transition(remains.id, ImportStatus.ORIGINAL_REMAINS)
            assertNull(imports.get(remains.id)!!.sourceUri)

            assertEquals(0L, database.queryLong("SELECT COUNT(*) FROM import_operations WHERE sourceUri IS NOT NULL"))
        }

    @Test
    fun invalidTransitionLeavesRowUnchanged() =
        runTest {
            val op = imports.create("content://provider/x")
            val failure = runCatching { imports.transition(op.id, ImportStatus.COMPLETED) }.exceptionOrNull()
            assertTrue(failure is InvalidImportTransitionException)
            assertEquals(op, imports.get(op.id))
        }

    @Test
    fun persistedCopyStatesRequireMediaItem() =
        runTest {
            val op = imports.create("content://provider/y")
            advanceToVerifying(op.id)
            assertTrue(runCatching { imports.transition(op.id, ImportStatus.READY_TO_DELETE_ORIGINAL) }.isFailure)
            assertEquals(ImportStatus.VERIFYING, imports.get(op.id)!!.status)
        }

    @Test
    fun sweepClearsUrisLeftOnTerminalRows() =
        runTest {
            val active = imports.create("content://provider/active")
            val dao = database.importOperationDao()
            val now = clock.instant()
            // Rows written outside the repository, e.g. by an older version.
            listOf(ImportStatus.FAILED, ImportStatus.ORIGINAL_REMAINS, ImportStatus.COMPLETED).forEachIndexed {
                index,
                status,
                ->
                val id = "stale-${index + 1}"
                dao.insert(ImportOperationEntity(id, "content://provider/$id", null, status, now, now, null))
            }

            assertEquals(3, imports.clearTerminalSourceUris())
            assertEquals(0, imports.clearTerminalSourceUris())
            listOf("stale-1", "stale-2", "stale-3").forEach { assertNull(imports.get(it)!!.sourceUri) }
            assertEquals("content://provider/active", imports.get(active.id)!!.sourceUri)
        }

    @Test
    fun deletingMediaUnlinksImportOperation() =
        runTest {
            val mediaId = media.add(item()).id
            val op = imports.create("content://provider/z")
            advanceToVerifying(op.id)
            imports.transition(op.id, ImportStatus.READY_TO_DELETE_ORIGINAL, mediaItemId = mediaId)
            imports.transition(op.id, ImportStatus.ORIGINAL_REMAINS)

            assertEquals(1, media.delete(listOf(mediaId)).size)
            assertNull(imports.get(op.id)!!.mediaItemId)
        }

    @Test
    fun failedTransactionRollsBack() =
        runTest {
            val failure =
                runCatching {
                    database.withWriteTransaction {
                        folders.create(name("Revertida"))
                        error("abort")
                    }
                }
            assertTrue(failure.isFailure)
            assertEquals(0L, database.queryLong("SELECT COUNT(*) FROM folders"))
        }

    @Test
    fun foreignKeyViolationIsRejectedByTheDatabase() =
        runTest {
            val failure =
                runCatching {
                    database.useWriterConnection { connection ->
                        connection.usePrepared(
                            "INSERT INTO media_items (id, folderId, objectName, mimeType, mediaKind, fileSize, " +
                                "importedAt, sortDate, encryptionVersion, status) " +
                                "VALUES ('x', 'no-folder', 'o', 'image/jpeg', 'IMAGE', 1, 0, 0, 1, 'READY')",
                        ) { it.step() }
                    }
                }
            assertTrue(failure.isFailure)
            assertEquals(0L, database.queryLong("SELECT COUNT(*) FROM media_items"))
        }
}
