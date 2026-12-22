package dev.myvault.data.folder

import androidx.paging.PagingSource
import androidx.paging.PagingState
import dev.myvault.data.media.GalleryLoadException
import dev.myvault.data.media.GalleryLockedException
import dev.myvault.data.media.LibraryAccess
import dev.myvault.domain.model.FolderCursor
import dev.myvault.domain.model.FolderSummary
import dev.myvault.domain.repository.PageLimits
import kotlinx.coroutines.CancellationException

/**
 * Keyset paging over the folders of one session, by `nameKey`, each row with
 * its item count (ADR 0017, D2). Same shape as `MediaPagingSource`: a key is
 * the cursor of a loaded folder; append reads after it, prepend before it,
 * and a refresh with a key loads up to half the load size before the key and
 * the rest from the key on. Nothing is read by offset.
 *
 * With [access] `null` (locked), or once its session is locked, every load
 * returns [LoadResult.Error] with [GalleryLockedException] without touching
 * the database; any other failure becomes [GalleryLoadException], without
 * cause.
 */
class FolderPagingSource(
    private val access: LibraryAccess?,
) : PagingSource<FolderCursor, FolderSummary>() {
    override suspend fun load(params: LoadParams<FolderCursor>): LoadResult<FolderCursor, FolderSummary> {
        val library = access
        if (library == null || !library.isOpen()) return LoadResult.Error(GalleryLockedException())
        val limit = params.loadSize.coerceIn(1, PageLimits.MAX_PAGE_SIZE)
        return try {
            when (params) {
                is LoadParams.Refresh -> refresh(library, params.key, limit)
                is LoadParams.Append -> append(library, params.key, limit)
                is LoadParams.Prepend -> prepend(library, params.key, limit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            LoadResult.Error(if (library.isOpen()) GalleryLoadException() else GalleryLockedException())
        }
    }

    private suspend fun after(
        library: LibraryAccess,
        cursor: FolderCursor?,
        limit: Int,
    ): List<FolderSummary> = library.folders.summariesAfter(limit, cursor).items

    /** The folders just before [cursor] in name order, nearest last. */
    private suspend fun before(
        library: LibraryAccess,
        cursor: FolderCursor,
        limit: Int,
    ): List<FolderSummary> = library.folders.summariesBefore(limit, cursor).asReversed()

    private suspend fun append(
        library: LibraryAccess,
        key: FolderCursor,
        limit: Int,
    ): LoadResult<FolderCursor, FolderSummary> {
        val items = after(library, key, limit)
        return LoadResult.Page(
            data = items,
            prevKey = items.firstOrNull()?.cursor,
            nextKey = if (items.size < limit) null else items.last().cursor,
        )
    }

    private suspend fun prepend(
        library: LibraryAccess,
        key: FolderCursor,
        limit: Int,
    ): LoadResult<FolderCursor, FolderSummary> {
        val items = before(library, key, limit)
        return LoadResult.Page(
            data = items,
            prevKey = if (items.size < limit) null else items.first().cursor,
            nextKey = items.lastOrNull()?.cursor,
        )
    }

    private suspend fun refresh(
        library: LibraryAccess,
        key: FolderCursor?,
        limit: Int,
    ): LoadResult<FolderCursor, FolderSummary> {
        if (key == null) {
            val items = after(library, null, limit)
            return LoadResult.Page(
                data = items,
                prevKey = null,
                nextKey = if (items.size < limit) null else items.last().cursor,
            )
        }
        val size = limit.coerceAtLeast(2)
        val beforeLimit = size / 2
        val earlier = before(library, key, beforeLimit)
        val fromKeyLimit = size - earlier.size
        // Starting after the last earlier folder includes the key's own row, if it still exists.
        val later = after(library, earlier.lastOrNull()?.cursor, fromKeyLimit)
        val items = earlier + later
        return LoadResult.Page(
            data = items,
            prevKey = if (earlier.size < beforeLimit) null else items.first().cursor,
            nextKey = if (later.size < fromKeyLimit) null else items.last().cursor,
        )
    }

    override fun getRefreshKey(state: PagingState<FolderCursor, FolderSummary>): FolderCursor? {
        val anchor = state.anchorPosition ?: return null
        return state.closestItemToPosition(anchor)?.cursor
    }
}
