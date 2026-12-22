package dev.myvault.data.folder

import androidx.paging.PagingConfig
import androidx.paging.PagingSource.LoadResult
import androidx.paging.testing.TestPager
import dev.myvault.data.media.GalleryLoadException
import dev.myvault.data.media.GalleryLockedException
import dev.myvault.data.media.InMemoryFolderRepository
import dev.myvault.data.media.InMemoryMediaRepository
import dev.myvault.data.media.LibraryAccess
import dev.myvault.data.media.media
import dev.myvault.domain.model.FolderCursor
import dev.myvault.domain.model.FolderSummary
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant

class FolderPagingSourceTest {
    private val media = InMemoryMediaRepository()
    private val folders = InMemoryFolderRepository(media)
    private var open = true
    private val access = LibraryAccess(media, { open }, emptyFlow(), folders, emptyFlow())
    private val config =
        PagingConfig(pageSize = 10, initialLoadSize = 10, prefetchDistance = 10, enablePlaceholders = false)

    private fun seed(count: Int) {
        repeat(count) { index -> folders.put("id-%03d".format(index), "Pasta %03d".format(index)) }
    }

    private fun LoadResult<FolderCursor, FolderSummary>?.page() =
        this as? LoadResult.Page ?: throw AssertionError("expected a page, got $this")

    private fun names(page: LoadResult.Page<FolderCursor, FolderSummary>) = page.data.map { it.folder.name.value }

    @Test
    fun firstPageIsOrderedByNameWithCounts() =
        runTest {
            folders.put("b", "beta")
            folders.put("a", "Álbum")
            folders.put("c", "ALFA")
            repeat(3) { media.put(media("m$it", Instant.EPOCH.plusSeconds(it.toLong()), folderId = "b")) }
            media.put(media("x", Instant.EPOCH, folderId = "c"))
            media.put(media("y", Instant.EPOCH))

            val page = TestPager(config, FolderPagingSource(access)).refresh().page()

            assertEquals(listOf("ALFA", "beta", "Álbum"), names(page))
            assertEquals(listOf(1, 3, 0), page.data.map { it.itemCount })
            assertNull(page.prevKey)
            assertNull(page.nextKey)
        }

    @Test
    fun appendWalksEveryFolderOnceByKeyset() =
        runTest {
            seed(25)
            val pager = TestPager(config, FolderPagingSource(access))

            pager.refresh()
            while (pager.append()?.page()?.nextKey != null) {
            }
            val all = pager.getPages().flatMap { page -> page.data.map { it.id } }

            assertEquals((0 until 25).map { "id-%03d".format(it) }, all)
        }

    @Test
    fun refreshWithAKeyLoadsHalfBeforeAndPrependsTheRest() =
        runTest {
            seed(40)
            val key = FolderCursor("pasta 020")
            val pager = TestPager(config, FolderPagingSource(access))

            val page = pager.refresh(initialKey = key).page()
            val before = pager.prepend().page()

            assertEquals((15 until 25).map { "Pasta %03d".format(it) }, names(page))
            assertEquals((5 until 15).map { "Pasta %03d".format(it) }, names(before))
        }

    @Test
    fun refreshKeyIsTheFolderClosestToTheAnchor() =
        runTest {
            seed(30)
            val source = FolderPagingSource(access)
            val pager = TestPager(config, source)
            pager.refresh()
            pager.append()

            val key = source.getRefreshKey(pager.getPagingState(anchorPosition = 12))

            assertEquals(FolderCursor("pasta 012"), key)
        }

    @Test
    fun lockedSourceErrorsWithoutReading() =
        runTest {
            seed(3)
            open = false

            val locked = TestPager(config, FolderPagingSource(access)).refresh() as LoadResult.Error
            val none = TestPager(config, FolderPagingSource(null)).refresh() as LoadResult.Error

            assertTrue(locked.throwable is GalleryLockedException)
            assertTrue(none.throwable is GalleryLockedException)
            assertEquals(0, folders.summaryQueries.get())
        }

    @Test
    fun aFailureIsGenericAndCarriesNoCause() =
        runTest {
            val failing =
                object : dev.myvault.domain.repository.FolderRepository by folders {
                    override suspend fun summariesAfter(
                        limit: Int,
                        after: FolderCursor?,
                    ) = throw IOException("private detail")
                }
            val source = FolderPagingSource(LibraryAccess(media, { true }, emptyFlow(), failing, emptyFlow()))

            val error = TestPager(config, source).refresh() as LoadResult.Error

            assertTrue(error.throwable is GalleryLoadException)
            assertNull(error.throwable.cause)
            assertFalse(
                error.throwable.message
                    .orEmpty()
                    .contains("private"),
            )
        }
}
