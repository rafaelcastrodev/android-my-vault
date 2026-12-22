package dev.myvault.data.media

import androidx.paging.PagingConfig
import androidx.paging.PagingSource.LoadResult
import androidx.paging.testing.TestPager
import dev.myvault.domain.model.GalleryMedia
import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.model.ThumbnailRef
import dev.myvault.feature.gallery.GalleryViewModel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant

/** ADR 0014, D1/D3/D4: keyset paging source driven by the paging library's own [TestPager]. */
class MediaPagingSourceTest {
    private val repository = InMemoryMediaRepository()
    private var open = true
    private val access =
        LibraryAccess(
            repository,
            isOpen = { open },
            changes = emptyFlow(),
            InMemoryFolderRepository(repository),
            emptyFlow(),
        )
    private val config = GalleryViewModel.PAGING_CONFIG

    private fun source(
        order: SortOrder = SortOrder.NEWEST_FIRST,
        scope: MediaScope = MediaScope.All,
        library: LibraryAccess? = access,
    ) = MediaPagingSource(library, order, scope)

    private fun pager(
        order: SortOrder = SortOrder.NEWEST_FIRST,
        scope: MediaScope = MediaScope.All,
    ) = TestPager(config, source(order, scope))

    /** [count] items one minute apart; every third shares its timestamp with the next, to exercise the id tiebreak. */
    private fun seed(
        count: Int,
        prefix: String = "m",
    ) {
        repeat(count) { index ->
            val minute = index - index % 3 / 2
            repository.put(media("$prefix${"%04d".format(index)}", T0.plusSeconds(60L * minute)))
        }
    }

    private fun expectedIds(
        order: SortOrder = SortOrder.NEWEST_FIRST,
        scope: MediaScope = MediaScope.All,
    ) = repository
        .ordered(order)
        .filter { scope != MediaScope.Unfiled || it.folderId == null }
        .map { it.id }

    private fun LoadResult<MediaCursor, GalleryMedia>.page(): LoadResult.Page<MediaCursor, GalleryMedia> =
        this as? LoadResult.Page ?: throw AssertionError("expected a page, got $this")

    /** Every loaded item, appending and prepending until both ends are reached. */
    private suspend fun TestPager<MediaCursor, GalleryMedia>.loadEverything(): List<String> {
        while (true) {
            val result = prepend() ?: break
            if (result.page().data.isEmpty()) break
        }
        while (true) {
            val result = append() ?: break
            if (result.page().data.isEmpty()) break
        }
        return getPages().flatMap { page -> page.data.map { it.id } }
    }

    @Test
    fun emptyLibraryEndsBothWays() =
        runTest {
            val page = pager().refresh().page()

            assertTrue(page.data.isEmpty())
            assertNull(page.prevKey)
            assertNull(page.nextKey)
        }

    @Test
    fun oneItem() =
        runTest {
            repository.put(media("only", T0))

            val page = pager().refresh().page()

            assertEquals(listOf("only"), page.data.map { it.id })
            assertNull(page.prevKey)
            assertNull(page.nextKey)
        }

    @Test
    fun mixedKindsComeInDateOrderAsTheReducedModel() =
        runTest {
            repository.put(media("photo", T0, MediaKind.IMAGE))
            repository.put(media("video", T0.plusSeconds(60), MediaKind.VIDEO, durationMs = 42_000))
            repository.put(media("broken", T0.plusSeconds(120), status = MediaStatus.ERROR, thumbnailName = null))

            val data = pager().refresh().page().data

            assertEquals(
                listOf(
                    GalleryMedia(
                        "broken",
                        MediaKind.IMAGE,
                        ThumbnailRef("broken", MediaKind.IMAGE, null),
                        T0.plusSeconds(120),
                        null,
                        true,
                    ),
                    GalleryMedia(
                        "video",
                        MediaKind.VIDEO,
                        ThumbnailRef("video", MediaKind.VIDEO, "tvideo"),
                        T0.plusSeconds(60),
                        42_000,
                        false,
                    ),
                    GalleryMedia(
                        "photo",
                        MediaKind.IMAGE,
                        ThumbnailRef("photo", MediaKind.IMAGE, "tphoto"),
                        T0,
                        null,
                        false,
                    ),
                ),
                data,
            )
            assertFalse("no identifiers in toString", data.toString().contains("photo"))
        }

    @Test
    fun initialLoadIsOnePageOfForty() =
        runTest {
            seed(1_000)

            val page = pager().refresh().page()

            assertEquals(40, page.data.size)
            assertEquals(expectedIds().take(40), page.data.map { it.id })
            assertEquals(1, repository.pageQueries.get())
            assertEquals(page.data.last().cursor, page.nextKey)
        }

    @Test
    fun appendingReachesTheEndWithoutRepeats() =
        runTest {
            seed(130)
            val pager = pager()
            pager.refresh()

            val ids = pager.loadEverything()

            assertEquals(expectedIds(), ids)
            assertEquals(ids.size, ids.toSet().size)
        }

    @Test
    fun oldestFirstReversesTheOrder() =
        runTest {
            seed(95)
            val pager = pager(SortOrder.OLDEST_FIRST)
            pager.refresh()

            assertEquals(expectedIds(SortOrder.OLDEST_FIRST), pager.loadEverything())
            assertEquals(expectedIds().reversed(), expectedIds(SortOrder.OLDEST_FIRST))
        }

    @Test
    fun refreshAtAKeyLoadsHalfBeforeAndPrependsTheRest() =
        runTest {
            seed(200)
            val all = expectedIds()
            val key = repository.ordered()[100].let { MediaCursor(it.sortDate, it.id) }
            val pager = pager()

            val page = pager.refresh(initialKey = key).page()

            assertEquals(all.subList(80, 120), page.data.map { it.id })
            assertEquals(page.data.first().cursor, page.prevKey)
            val prepended = pager.prepend()!!.page()
            assertEquals(all.subList(40, 80), prepended.data.map { it.id })
            assertEquals(all, pager.loadEverything())
        }

    @Test
    fun refreshNearTheTopStartsAtTheTop() =
        runTest {
            seed(100)
            val key = repository.ordered()[5].let { MediaCursor(it.sortDate, it.id) }

            val page = pager().refresh(initialKey = key).page()

            assertEquals(expectedIds().take(40), page.data.map { it.id })
            assertNull("the start was reached", page.prevKey)
        }

    @Test
    fun refreshOfOneItemStillStartsAtTheKey() =
        runTest {
            seed(20)
            val all = expectedIds()
            val key = repository.ordered()[10].let { MediaCursor(it.sortDate, it.id) }
            val tiny = PagingConfig(pageSize = 1, prefetchDistance = 1, enablePlaceholders = false, initialLoadSize = 1)

            val page = TestPager(tiny, source()).refresh(initialKey = key).page()

            assertEquals(all.subList(9, 11), page.data.map { it.id })
        }

    @Test
    fun refreshAfterInsertKeepsTheAnchorAndRepeatsNothing() =
        runTest {
            seed(200)
            val first = pager()
            first.refresh()
            first.append()
            first.append()
            val anchorId = expectedIds()[90]
            val state = first.getPagingState { it.id == anchorId }
            val refreshKey = source().getRefreshKey(state)

            // Newer than everything, inside the loaded window, and older than everything.
            repository.put(media("new-top", T0.plusSeconds(1_000_000)))
            repository.put(media("new-mid", repository.ordered()[60].sortDate.minusMillis(1)))
            repository.put(media("new-bottom", T0.minusSeconds(60)))
            val second = pager()
            val page = second.refresh(initialKey = refreshKey).page()

            assertTrue(page.data.any { it.id == anchorId })
            val ids = second.loadEverything()
            assertEquals(expectedIds(), ids)
            assertTrue(ids.containsAll(listOf("new-top", "new-mid", "new-bottom")))
        }

    @Test
    fun refreshAfterDeletingTheAnchorItself() =
        runTest {
            seed(150)
            val all = expectedIds()
            val anchor = repository.ordered()[70]
            val refreshKey = MediaCursor(anchor.sortDate, anchor.id)
            repository.remove(anchor.id)
            repository.remove(all[71])

            val pager = pager()
            val page = pager.refresh(initialKey = refreshKey).page()

            val ids = page.data.map { it.id }
            assertEquals(all.subList(50, 70) + all.subList(72, 92), ids)
            assertEquals(expectedIds(), pager.loadEverything())
        }

    @Test
    fun refreshAfterMovingItemsOutOfTheListedScope() =
        runTest {
            seed(120)
            val pager = pager(scope = MediaScope.Unfiled)
            pager.refresh()
            pager.append()
            val moved = expectedIds().filterIndexed { index, _ -> index % 4 == 0 }
            repository.move(moved, "folder")
            val anchor = repository.ordered()[50]

            val second = pager(scope = MediaScope.Unfiled)
            second.refresh(initialKey = MediaCursor(anchor.sortDate, anchor.id))
            val ids = second.loadEverything()

            assertEquals(expectedIds(scope = MediaScope.Unfiled), ids)
            assertTrue(ids.none { it in moved })
            assertEquals(120 - moved.size, ids.size)
        }

    @Test
    fun theRefreshKeyIsTheItemClosestToTheAnchor() =
        runTest {
            seed(100)
            val pager = pager()
            pager.refresh()
            pager.append()

            val key = source().getRefreshKey(pager.getPagingState(anchorPosition = 55))

            assertEquals(repository.ordered()[55].let { MediaCursor(it.sortDate, it.id) }, key)
            assertNull(source().getRefreshKey(pager.getPagingState(anchorPosition = 0).copyWithoutAnchor()))
        }

    @Test
    fun lockedWithoutLibraryReadsNothing() =
        runTest {
            seed(10)

            val result = TestPager(config, source(library = null)).refresh()

            assertTrue((result as LoadResult.Error).throwable is GalleryLockedException)
            assertEquals(0, repository.pageQueries.get())
        }

    @Test
    fun lockedSessionReadsNothing() =
        runTest {
            seed(100)
            val pager = pager()
            pager.refresh()
            open = false

            val result = pager.append()

            assertTrue((result as LoadResult.Error).throwable is GalleryLockedException)
            assertEquals(1, repository.pageQueries.get())
        }

    @Test
    fun aFailingQueryBecomesAGenericError() =
        runTest {
            repository.failure = IOException("disk detail /data/user/0/secret")

            val error = pager().refresh() as LoadResult.Error

            assertTrue(error.throwable is GalleryLoadException)
            assertNull(error.throwable.cause)
            assertFalse(
                error.throwable.message
                    .orEmpty()
                    .contains("secret"),
            )
        }

    @Test
    fun aQueryFailingBecauseOfALockReportsLocked() =
        runTest {
            repository.failure = IllegalStateException("closed")
            // Opened before the lock; the query then fails on the closed database.
            val source =
                MediaPagingSource(
                    LibraryAccess(repository, isOpen = {
                        repository.pageQueries.get() == 0
                    }, emptyFlow(), InMemoryFolderRepository(repository), emptyFlow()),
                    SortOrder.NEWEST_FIRST,
                )

            val error = TestPager(config, source).refresh() as LoadResult.Error

            assertTrue(error.throwable is GalleryLockedException)
        }

    private companion object {
        val T0: Instant = Instant.parse("2026-12-18T12:00:00Z")

        fun <K : Any, V : Any> androidx.paging.PagingState<K, V>.copyWithoutAnchor() =
            androidx.paging.PagingState(pages, null, config, 0)
    }
}
