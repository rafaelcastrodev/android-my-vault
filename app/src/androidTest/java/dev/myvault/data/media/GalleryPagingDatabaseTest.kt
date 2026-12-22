package dev.myvault.data.media

import android.util.Log
import androidx.paging.PagingConfig
import androidx.paging.PagingSource.LoadResult
import androidx.paging.testing.TestPager
import androidx.room3.useReaderConnection
import androidx.room3.withWriteTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.database.TestDatabases
import dev.myvault.core.database.VaultDatabase
import dev.myvault.core.database.dao.MediaPageSql
import dev.myvault.core.database.entity.MediaItemEntity
import dev.myvault.data.folder.RoomFolderRepository
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameResult
import dev.myvault.domain.model.GalleryMedia
import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.SortOrder
import dev.myvault.feature.gallery.GalleryViewModel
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * ADR 0014 against the real SQLCipher database (single connection, ADR
 * 0007): 10 000 metadata-only rows (no objects), the query plan of every
 * keyset query, time per page at any depth and writes in the middle of
 * paging, observed through Room's invalidation tracker.
 */
@RunWith(AndroidJUnit4::class)
class GalleryPagingDatabaseTest {
    private val databases = TestDatabases()
    private lateinit var database: VaultDatabase
    private val config = GalleryViewModel.PAGING_CONFIG

    /**
     * D3 without page dropping: [TestPager] honours `maxSize` and would drop
     * the pages a whole-library walk needs to compare.
     */
    private val walkConfig =
        PagingConfig(
            pageSize = config.pageSize,
            prefetchDistance = config.prefetchDistance,
            enablePlaceholders = false,
            initialLoadSize = config.initialLoadSize,
        )

    @Before
    fun setUp() {
        database = databases.open().database
        runBlocking { insertRows(ROWS) }
    }

    @After
    fun tearDown() = databases.cleanUp()

    /** One transaction; one row every 20 minutes with some timestamps shared, about 4.5 months. */
    private suspend fun insertRows(count: Int) {
        val dao = database.mediaItemDao()
        database.withWriteTransaction {
            repeat(count) { index ->
                val date = Instant.ofEpochMilli(T0 - (index - index % 4 / 3) * 1_200_000L)
                val video = index % 5 == 0
                dao.insert(
                    MediaItemEntity(
                        id = UUID.randomUUID().toString(),
                        folderId = null,
                        objectName = "%032x".format(index),
                        thumbnailName = "%032x".format(ROWS + index),
                        mimeType = if (video) "video/mp4" else "image/jpeg",
                        mediaKind = if (video) MediaKind.VIDEO else MediaKind.IMAGE,
                        fileSize = 1_000L + index,
                        originalDate = date,
                        importedAt = date,
                        sortDate = date,
                        durationMs = if (video) 1_000L * index else null,
                        width = 4000,
                        height = 3000,
                        encryptionVersion = 1,
                        status = if (index % 997 == 0) MediaStatus.ERROR else MediaStatus.READY,
                        contentSha256 = null,
                    ),
                )
            }
        }
    }

    private fun access() =
        LibraryAccess(
            media = RoomMediaRepository(database),
            isOpen = { true },
            changes = database.invalidationTracker.createFlow("media_items", emitInitialState = false).map { },
            folders = RoomFolderRepository(database),
            folderChanges =
                database.invalidationTracker.createFlow("folders", "media_items", emitInitialState = false).map { },
        )

    /** Every id in display order, read in one query (test only: the app never does this). */
    private suspend fun allIds(order: SortOrder = SortOrder.NEWEST_FIRST): List<String> =
        database.useReaderConnection { connection ->
            val direction = if (order == SortOrder.NEWEST_FIRST) "DESC" else "ASC"
            connection.usePrepared("SELECT id FROM media_items ORDER BY sortDate $direction, id $direction") {
                buildList { while (it.step()) add(it.getText(0)) }
            }
        }

    private suspend fun queryPlan(sql: String): List<String> =
        database.useReaderConnection { connection ->
            connection.usePrepared("EXPLAIN QUERY PLAN $sql") { buildList { while (it.step()) add(it.getText(3)) } }
        }

    private fun LoadResult<MediaCursor, GalleryMedia>?.page() =
        this as? LoadResult.Page ?: throw AssertionError("expected a page, got $this")

    private suspend fun TestPager<MediaCursor, GalleryMedia>.loadEverything(): List<String> {
        while (prepend()?.page()?.data?.isNotEmpty() == true) {
        }
        while (append()?.page()?.data?.isNotEmpty() == true) {
        }
        return getPages().flatMap { page -> page.data.map { it.id } }
    }

    @Test
    fun everyKeysetQueryIsARangeSearchOnAnIndex() =
        runBlocking {
            val queries =
                mapOf(
                    MediaPageSql.ALL_DESC to "index_media_items_sortDate_id ((sortDate,id)<(?,?))",
                    MediaPageSql.ALL_ASC to "index_media_items_sortDate_id ((sortDate,id)>(?,?))",
                    MediaPageSql.PHOTO_DESC to "index_media_items_sortDate_id ((sortDate,id)<(?,?))",
                    MediaPageSql.PHOTO_ASC to "index_media_items_sortDate_id ((sortDate,id)>(?,?))",
                    MediaPageSql.UNFILED_DESC to
                        "index_media_items_folderId_sortDate_id (folderId=? AND (sortDate,id)<(?,?))",
                    MediaPageSql.UNFILED_ASC to
                        "index_media_items_folderId_sortDate_id (folderId=? AND (sortDate,id)>(?,?))",
                    MediaPageSql.FOLDER_DESC to
                        "index_media_items_folderId_sortDate_id (folderId=? AND (sortDate,id)<(?,?))",
                    MediaPageSql.FOLDER_ASC to
                        "index_media_items_folderId_sortDate_id (folderId=? AND (sortDate,id)>(?,?))",
                )
            queries.forEach { (sql, expected) ->
                val plan = queryPlan(sql)
                Log.i(TAG, "plan: $plan")
                assertEquals(sql, listOf("SEARCH media_items USING INDEX $expected"), plan)
            }
        }

    @Test
    fun photoNeighborsSkipVideosInBothOrdersAndHandleTiesAndMissingAnchors() =
        runBlocking {
            val repository = RoomMediaRepository(database)
            val sql = "SELECT id, sortDate FROM media_items WHERE mediaKind = 'IMAGE' " + "ORDER BY sortDate, id"
            val photos =
                database.useReaderConnection { connection ->
                    connection.usePrepared(sql) {
                        buildList {
                            while (it.step()) {
                                add(MediaCursor(Instant.ofEpochMilli(it.getLong(1)), it.getText(0)))
                            }
                        }
                    }
                }

            suspend fun adjacent(
                order: SortOrder,
                cursor: MediaCursor,
            ) = repository.photoNeighbor(order, cursor)?.id
            for (index in listOf(0, 1, 399, 4000, photos.lastIndex)) {
                val anchor = photos[index]
                assertEquals(photos.getOrNull(index + 1)?.id, adjacent(SortOrder.OLDEST_FIRST, anchor))
                assertEquals(photos.getOrNull(index - 1)?.id, adjacent(SortOrder.NEWEST_FIRST, anchor))
            }
            val removed = photos[399]
            repository.delete(listOf(removed.id))
            assertEquals(photos[400].id, adjacent(SortOrder.OLDEST_FIRST, removed))
            assertEquals(photos[398].id, adjacent(SortOrder.NEWEST_FIRST, removed))
        }

    @Test
    fun pagingThroughTenThousandRowsTakesTheSameTimeAtAnyDepth() =
        runBlocking {
            val expected = allIds()
            val pager = TestPager(walkConfig, MediaPagingSource(access(), SortOrder.NEWEST_FIRST))
            val times = mutableListOf<Long>()

            var started = System.nanoTime()
            var result: LoadResult<MediaCursor, GalleryMedia>? = pager.refresh()
            while (true) {
                times += System.nanoTime() - started
                if (result.page().nextKey == null) break
                started = System.nanoTime()
                result = pager.append()
            }
            val ids = pager.getPages().flatMap { page -> page.data.map { it.id } }

            assertEquals(expected, ids)
            assertEquals(ROWS, ids.toSet().size)
            val sorted = times.sorted()
            val medianUs = sorted[sorted.size / 2] / 1_000
            val p95Us = sorted[sorted.size * 95 / 100] / 1_000
            Log.i(TAG, "walk pages=${times.size} medianUs=$medianUs p95Us=$p95Us maxUs=${sorted.last() / 1_000}")
            assertTrue("median page $medianUs us", medianUs < 50_000)

            // Top and deep pages alternated, so both are measured in the same device state.
            val media = RoomMediaRepository(database)
            val deep = checkNotNull(media.get(expected[9_000])).let { MediaCursor(it.sortDate, it.id) }
            val top = mutableListOf<Long>()
            val bottom = mutableListOf<Long>()
            repeat(25) {
                var t = System.nanoTime()
                media.listPage(MediaScope.All, SortOrder.NEWEST_FIRST, 40, null)
                top += System.nanoTime() - t
                t = System.nanoTime()
                media.listPage(MediaScope.All, SortOrder.NEWEST_FIRST, 40, deep)
                bottom += System.nanoTime() - t
            }
            val topUs = top.sorted()[top.size / 2] / 1_000
            val deepUs = bottom.sorted()[bottom.size / 2] / 1_000
            Log.i(TAG, "alternated medians: topUs=$topUs deepUs=$deepUs (row 9000)")
            // Keyset: a page 9000 rows deep costs about as much as the first (an offset would grow).
            assertTrue("top $topUs us, deep $deepUs us", deepUs < topUs * 2 + 2_000)
        }

    @Test
    fun refreshDeepInTheLibraryIsCentredOnTheAnchor() =
        runBlocking {
            val expected = allIds()
            val anchorId = expected[8_000]
            val anchor = checkNotNull(RoomMediaRepository(database).get(anchorId))
            val pager = TestPager(config, MediaPagingSource(access(), SortOrder.NEWEST_FIRST))

            val started = System.nanoTime()
            val page = pager.refresh(initialKey = MediaCursor(anchor.sortDate, anchor.id)).page()
            val elapsedUs = (System.nanoTime() - started) / 1_000

            Log.i(TAG, "deep refresh us=$elapsedUs")
            assertEquals(expected.subList(7_980, 8_020), page.data.map { it.id })
            val prepended = pager.prepend().page()
            assertEquals(expected.subList(7_940, 7_980), prepended.data.map { it.id })
        }

    @Test
    fun oldestFirstPagesThroughTheSameRowsReversed() =
        runBlocking {
            val pager = TestPager(walkConfig, MediaPagingSource(access(), SortOrder.OLDEST_FIRST))
            pager.refresh()

            assertEquals(allIds(SortOrder.OLDEST_FIRST), pager.loadEverything())
        }

    @Test
    fun writesInTheMiddleOfPagingInvalidateAndRepeatNothing() =
        runBlocking {
            val access = access()
            val media = access.media
            val invalidations = Channel<Unit>(Channel.UNLIMITED)
            val watcher = launch(Dispatchers.Default) { access.changes.collect { invalidations.send(Unit) } }
            // The tracker installs its triggers once the flow is collected.
            delay(500)

            suspend fun awaitInvalidation(what: String) {
                withTimeout(5_000) { invalidations.receive() }
                while (invalidations.tryReceive().isSuccess) {
                }
                Log.i(TAG, "invalidated by $what")
            }

            val first = TestPager(config, MediaPagingSource(access, SortOrder.NEWEST_FIRST))
            first.refresh()
            repeat(3) { first.append() }
            val before = allIds()
            val anchorId = before[100]

            // Insert newer than all, inside the loaded window and at the bottom.
            val folders = RoomFolderRepository(database)
            val folder = folders.create((FolderName.parse("Pasta") as FolderNameResult.Valid).name)
            database.withWriteTransaction {
                val dao = database.mediaItemDao()
                listOf(T0 + 1_000_000, T0 - 60 * 1_200_000L - 1, T0 - ROWS * 1_200_000L).forEachIndexed {
                    index,
                    millis,
                    ->
                    val date = Instant.ofEpochMilli(millis)
                    dao.insert(
                        MediaItemEntity(
                            "new-$index",
                            null,
                            "%032x".format(3 * ROWS + index),
                            null,
                            "image/jpeg",
                            MediaKind.IMAGE,
                            1,
                            date,
                            date,
                            date,
                            null,
                            null,
                            null,
                            1,
                            MediaStatus.READY,
                            null,
                        ),
                    )
                }
            }
            awaitInvalidation("insert")
            assertEquals(1, media.delete(listOf(before[90])).size)
            awaitInvalidation("delete")
            assertEquals(5, media.move(before.subList(110, 115), folder.id))
            awaitInvalidation("move")
            assertTrue(media.replaceThumbnail(before[120], "%032x".format(ROWS + 120), "%032x".format(4 * ROWS)))
            awaitInvalidation("thumbnail repair")

            val refreshKey =
                MediaPagingSource(access, SortOrder.NEWEST_FIRST).getRefreshKey(
                    first.getPagingState {
                        it.id ==
                            anchorId
                    },
                )
            val second = TestPager(walkConfig, MediaPagingSource(access, SortOrder.NEWEST_FIRST))
            val page = second.refresh(initialKey = refreshKey).page()
            val ids = second.loadEverything()
            watcher.cancel()

            assertTrue(page.data.any { it.id == anchorId })
            assertEquals(allIds(), ids)
            assertEquals(ids.size, ids.toSet().size)
            assertEquals(ROWS + 3 - 1, ids.size)
            assertFalse(before[90] in ids)
            assertTrue(ids.containsAll(listOf("new-0", "new-1", "new-2")))
        }

    private companion object {
        const val TAG = "VaultGalleryBenchmark"
        const val ROWS = 10_000
        val T0 = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
    }
}
