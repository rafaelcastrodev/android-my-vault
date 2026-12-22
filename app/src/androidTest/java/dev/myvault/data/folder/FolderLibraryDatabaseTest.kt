package dev.myvault.data.folder

import android.util.Log
import androidx.paging.PagingConfig
import androidx.paging.PagingSource.LoadResult
import androidx.paging.testing.TestPager
import androidx.room3.useReaderConnection
import androidx.room3.useWriterConnection
import androidx.room3.withWriteTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.database.TestDatabases
import dev.myvault.core.database.VaultDatabase
import dev.myvault.core.database.dao.FolderPageSql
import dev.myvault.core.database.dao.MediaPageSql
import dev.myvault.core.database.entity.MediaItemEntity
import dev.myvault.data.media.LibraryAccess
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.FolderCursor
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameResult
import dev.myvault.domain.model.FolderSummary
import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.SortOrder
import dev.myvault.feature.folders.FOLDER_PAGING_CONFIG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * ADR 0017 against the real SQLCipher database (single connection, ADR 0007):
 * folder pages with counts, deleting a folder, moving more than 500 items
 * in one transaction, scoped photo neighbours and the query plans.
 */
@RunWith(AndroidJUnit4::class)
class FolderLibraryDatabaseTest {
    private val databases = TestDatabases()
    private lateinit var database: VaultDatabase
    private lateinit var folders: RoomFolderRepository
    private lateinit var media: RoomMediaRepository
    private var nextObject = 0

    @Before
    fun setUp() {
        database = databases.open().database
        folders = RoomFolderRepository(database)
        media = RoomMediaRepository(database)
    }

    @After
    fun tearDown() = databases.cleanUp()

    private fun name(text: String): FolderName = (FolderName.parse(text) as FolderNameResult.Valid).name

    /** Metadata-only rows (no objects), one transaction; returns their ids in insertion order. */
    private suspend fun insertItems(
        count: Int,
        folderId: String?,
        kindOf: (Int) -> MediaKind = { MediaKind.IMAGE },
        startMillis: Long = T0,
    ): List<String> {
        val dao = database.mediaItemDao()
        val ids = mutableListOf<String>()
        database.withWriteTransaction {
            repeat(count) { index ->
                val date = Instant.ofEpochMilli(startMillis - index * 60_000L)
                val kind = kindOf(index)
                val id = UUID.randomUUID().toString()
                dao.insert(
                    MediaItemEntity(
                        id = id,
                        folderId = folderId,
                        objectName = "%032x".format(nextObject++),
                        thumbnailName = null,
                        mimeType = if (kind == MediaKind.VIDEO) "video/mp4" else "image/jpeg",
                        mediaKind = kind,
                        fileSize = 1,
                        originalDate = date,
                        importedAt = date,
                        sortDate = date,
                        durationMs = null,
                        width = null,
                        height = null,
                        encryptionVersion = 1,
                        status = MediaStatus.READY,
                        contentSha256 = null,
                    ),
                )
                ids += id
            }
        }
        return ids
    }

    private fun access() =
        LibraryAccess(
            media = media,
            isOpen = { true },
            changes = database.invalidationTracker.createFlow("media_items", emitInitialState = false).map { },
            folders = folders,
            folderChanges =
                database.invalidationTracker
                    .createFlow("folders", "media_items", emitInitialState = false)
                    .map { },
        )

    private suspend fun queryPlan(sql: String): List<String> =
        database.useReaderConnection { connection ->
            connection.usePrepared("EXPLAIN QUERY PLAN $sql") { buildList { while (it.step()) add(it.getText(3)) } }
        }

    private suspend fun countsBySql(): Map<String, Int> =
        database.useReaderConnection { connection ->
            connection.usePrepared(
                "SELECT f.id, COUNT(m.id) FROM folders f LEFT JOIN media_items m ON m.folderId = f.id GROUP BY f.id",
            ) { buildMap { while (it.step()) put(it.getText(0), it.getLong(1).toInt()) } }
        }

    private fun LoadResult<FolderCursor, FolderSummary>?.page() =
        this as? LoadResult.Page ?: throw AssertionError("expected a page, got $this")

    @Test
    fun folderPagesCarryTheirCountsInNameOrder() =
        runBlocking {
            val created = mutableListOf<Folder>()
            repeat(150) { index ->
                val prefix = listOf("Álbum", "alfa", "Beta", "ÉPOCA", "zeta")[index % 5]
                created += folders.create(name("$prefix %03d".format(index)))
            }
            created.forEachIndexed { index, folder -> if (index % 7 == 0) insertItems(index % 13, folder.id) }
            insertItems(25, null)
            val big = created[42]
            insertItems(5_000, big.id)

            val pager =
                TestPager(
                    PagingConfig(
                        pageSize = 40,
                        initialLoadSize = 40,
                        prefetchDistance = 40,
                        enablePlaceholders = false,
                    ),
                    FolderPagingSource(access()),
                )
            val times = mutableListOf<Long>()
            var started = System.nanoTime()
            var result: LoadResult<FolderCursor, FolderSummary>? = pager.refresh()
            while (true) {
                times += System.nanoTime() - started
                if (result.page().nextKey == null) break
                started = System.nanoTime()
                result = pager.append()
            }
            val all = pager.getPages().flatMap { it.data }
            Log.i(TAG, "folder pages=${times.size} us=${times.map { it / 1_000 }}")

            assertEquals(150, all.size)
            assertEquals(created.map { it.name.key }.sorted(), all.map { it.folder.name.key })
            assertEquals(countsBySql(), all.associate { it.id to it.itemCount })
            // Folder 42 got 42 % 13 = 3 items in the loop above, plus the 5 000.
            assertEquals(5_003, all.single { it.id == big.id }.itemCount)
            assertEquals(25, media.count(MediaScope.Unfiled))
            assertEquals(countsBySql().getValue(big.id), media.count(MediaScope.InFolder(big.id)))

            // Refresh centred on a folder near the end, as after an invalidation.
            val refreshed =
                TestPager(FOLDER_PAGING_CONFIG, FolderPagingSource(access()))
                    .refresh(initialKey = all[120].cursor)
                    .page()
            assertEquals(all.subList(100, 140).map { it.id }, refreshed.data.map { it.id })
        }

    @Test
    fun deletingAFolderUnfilesItsItemsInOneTransactionAndInvalidatesMedia() =
        runBlocking {
            val folder = folders.create(name("Viagem"))
            val other = folders.create(name("Outra"))
            val inFolder = insertItems(50, folder.id)
            insertItems(5, other.id)
            insertItems(3, null)
            val mediaChanges = Channel<Unit>(Channel.UNLIMITED)
            val folderChanges = Channel<Unit>(Channel.UNLIMITED)
            val access = access()
            val watchers =
                listOf(
                    launch(Dispatchers.Default) { access.changes.collect { mediaChanges.send(Unit) } },
                    launch(Dispatchers.Default) { access.folderChanges.collect { folderChanges.send(Unit) } },
                )
            // The tracker installs its triggers once the flows are collected.
            delay(500)

            assertTrue(folders.delete(folder.id))
            withTimeout(5_000) { mediaChanges.receive() }
            withTimeout(5_000) { folderChanges.receive() }
            watchers.forEach { it.cancel() }

            assertNull(folders.get(folder.id))
            assertEquals(53, media.count(MediaScope.Unfiled))
            assertEquals(5, media.count(MediaScope.InFolder(other.id)))
            inFolder.forEach { assertNull(media.get(it)?.folderId) }
            assertFalse(folders.delete(folder.id))
        }

    @Test
    fun movingMoreThan500ItemsIsOneTransaction() =
        runBlocking {
            val folder = folders.create(name("Grande"))
            val ids = insertItems(1_200, null)

            val started = System.nanoTime()
            assertEquals(1_200, media.move(ids, folder.id))
            Log.i(TAG, "move 1200 us=${(System.nanoTime() - started) / 1_000}")
            assertEquals(1_200, media.count(MediaScope.InFolder(folder.id)))

            // A failure inside the third chunk (ids 1000..1199) must roll back the first two as well.
            database.useWriterConnection { connection ->
                connection.usePrepared(
                    "CREATE TEMP TRIGGER fail_move BEFORE UPDATE OF folderId ON media_items " +
                        "WHEN NEW.id = '${ids[1_100]}' BEGIN SELECT RAISE(ABORT, 'test'); END",
                ) { it.step() }
            }
            try {
                media.move(ids, null)
                fail("the trigger should abort the move")
            } catch (_: Exception) {
                // Expected: the whole transaction is rolled back.
            }
            assertEquals(1_200, media.count(MediaScope.InFolder(folder.id)))
            assertEquals(0, media.count(MediaScope.Unfiled))
        }

    @Test
    fun photoNeighboursStayInsideTheFolderOrTheUnfiledItems() =
        runBlocking {
            val folder = folders.create(name("Fotos"))
            // Interleaved: folder items (every 3rd a video) and unfiled photos at alternating minutes.
            val inFolder =
                insertItems(30, folder.id, kindOf = {
                    if (it % 3 ==
                        0
                    ) {
                        MediaKind.VIDEO
                    } else {
                        MediaKind.IMAGE
                    }
                })
            val unfiled = insertItems(30, null, startMillis = T0 - 30_000)
            val folderPhotos =
                inFolder.filterIndexed { index, _ -> index % 3 != 0 }.map { checkNotNull(media.get(it)) }
            val unfiledPhotos = unfiled.map { checkNotNull(media.get(it)) }

            for (index in listOf(0, 5, folderPhotos.lastIndex)) {
                val anchor = folderPhotos[index].let { MediaCursor(it.sortDate, it.id) }
                val scope = MediaScope.InFolder(folder.id)
                // Inserted newest first: the next item in NEWEST_FIRST order is the next index.
                assertEquals(
                    folderPhotos.getOrNull(index + 1)?.id,
                    media.photoNeighbor(SortOrder.NEWEST_FIRST, anchor, scope)?.id,
                )
                assertEquals(
                    folderPhotos.getOrNull(index - 1)?.id,
                    media.photoNeighbor(SortOrder.OLDEST_FIRST, anchor, scope)?.id,
                )
            }
            val anchor = unfiledPhotos[10].let { MediaCursor(it.sortDate, it.id) }
            assertEquals(
                unfiledPhotos[11].id,
                media.photoNeighbor(SortOrder.NEWEST_FIRST, anchor, MediaScope.Unfiled)?.id,
            )
            assertEquals(
                unfiledPhotos[9].id,
                media.photoNeighbor(SortOrder.OLDEST_FIRST, anchor, MediaScope.Unfiled)?.id,
            )
        }

    @Test
    fun theNewQueriesSearchTheirIndexes() =
        runBlocking {
            val folder = folders.create(name("Plano"))
            insertItems(2_000, folder.id)
            insertItems(2_000, null)
            repeat(50) { folders.create(name("Pasta $it")) }

            val ranges =
                mapOf(
                    MediaPageSql.PHOTO_FOLDER_DESC to
                        "index_media_items_folderId_sortDate_id (folderId=? AND (sortDate,id)<(?,?))",
                    MediaPageSql.PHOTO_FOLDER_ASC to
                        "index_media_items_folderId_sortDate_id (folderId=? AND (sortDate,id)>(?,?))",
                    MediaPageSql.PHOTO_UNFILED_DESC to
                        "index_media_items_folderId_sortDate_id (folderId=? AND (sortDate,id)<(?,?))",
                    MediaPageSql.PHOTO_UNFILED_ASC to
                        "index_media_items_folderId_sortDate_id (folderId=? AND (sortDate,id)>(?,?))",
                )
            ranges.forEach { (sql, expected) ->
                val plan = queryPlan(sql)
                Log.i(TAG, "plan: $plan")
                assertEquals(sql, listOf("SEARCH media_items USING INDEX $expected"), plan)
            }
            for (sql in listOf(MediaPageSql.COUNT_FOLDER, MediaPageSql.COUNT_UNFILED)) {
                val plan = queryPlan(sql)
                Log.i(TAG, "plan: $plan")
                assertEquals(
                    sql,
                    listOf(
                        "SEARCH media_items USING COVERING INDEX index_media_items_folderId_sortDate_id (folderId=?)",
                    ),
                    plan,
                )
            }
            val unfile = queryPlan(MediaPageSql.UNFILE)
            Log.i(TAG, "plan: $unfile")
            assertEquals(
                listOf("SEARCH media_items USING COVERING INDEX index_media_items_folderId_sortDate_id (folderId=?)"),
                unfile,
            )
            for ((sql, range) in listOf(FolderPageSql.AFTER to "(nameKey>?)", FolderPageSql.BEFORE to "(nameKey<?)")) {
                val plan = queryPlan(sql)
                Log.i(TAG, "plan: $plan")
                assertEquals(sql, "SEARCH f USING INDEX index_folders_nameKey $range", plan.first())
                assertTrue(sql, plan.any { it.startsWith("CORRELATED SCALAR SUBQUERY") })
                assertTrue(
                    sql,
                    plan.contains(
                        "SEARCH m USING COVERING INDEX index_media_items_folderId_sortDate_id (folderId=?)",
                    ),
                )
                assertTrue(sql, plan.none { it.startsWith("SCAN") || it.contains("TEMP B-TREE") })
            }
        }

    private companion object {
        const val TAG = "VaultFolderBenchmark"
        val T0 = Instant.parse("2026-12-22T12:00:00Z").toEpochMilli()
    }
}
