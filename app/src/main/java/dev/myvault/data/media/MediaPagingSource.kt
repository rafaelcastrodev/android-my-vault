package dev.myvault.data.media

import androidx.paging.PagingSource
import androidx.paging.PagingState
import dev.myvault.domain.model.GalleryMedia
import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.model.toGalleryMedia
import dev.myvault.domain.repository.PageLimits
import kotlinx.coroutines.CancellationException

/** The vault was locked: the source holds no open database. Carries no detail. */
class GalleryLockedException : Exception("Vault locked")

/** A page query failed; the cause is dropped so nothing internal reaches the UI. */
class GalleryLoadException : Exception("Gallery page failed")

/**
 * Keyset paging over [LibraryAccess.media] (ADR 0014, D1).
 *
 * A key is the cursor of a loaded item; the database is never asked for an
 * offset, so a page costs the same at any depth and an insert or delete
 * elsewhere cannot shift a page onto rows already shown.
 * - **Append** loads the items after the key.
 * - **Prepend** loads the items before the key with the opposite order and
 *   reverses them.
 * - **Refresh** with a key (an item near the anchor, [getRefreshKey]) loads
 *   up to half the load size before the key and the rest from the key on,
 *   so the visible area survives an invalidation; without a key it loads
 *   from the start.
 *
 * With [access] `null` (locked), or once its session is locked, every load
 * returns [LoadResult.Error] with [GalleryLockedException] without touching
 * the database (D4).
 */
class MediaPagingSource(
    private val access: LibraryAccess?,
    private val order: SortOrder,
    private val scope: MediaScope = MediaScope.All,
) : PagingSource<MediaCursor, GalleryMedia>() {
    override suspend fun load(params: LoadParams<MediaCursor>): LoadResult<MediaCursor, GalleryMedia> {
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
            // A lock closes the database under a running query; any other failure stays generic.
            LoadResult.Error(if (library.isOpen()) GalleryLoadException() else GalleryLockedException())
        }
    }

    private suspend fun after(
        library: LibraryAccess,
        cursor: MediaCursor?,
        limit: Int,
    ): List<GalleryMedia> =
        library.media
            .listPage(scope, order, limit, cursor)
            .items
            .map { it.toGalleryMedia() }

    /** The items just before [cursor] in display order, nearest last. */
    private suspend fun before(
        library: LibraryAccess,
        cursor: MediaCursor,
        limit: Int,
    ): List<GalleryMedia> =
        library.media
            .listPage(scope, order.opposite(), limit, cursor)
            .items
            .asReversed()
            .map { it.toGalleryMedia() }

    private suspend fun append(
        library: LibraryAccess,
        key: MediaCursor,
        limit: Int,
    ): LoadResult<MediaCursor, GalleryMedia> {
        val items = after(library, key, limit)
        return LoadResult.Page(
            data = items,
            prevKey = items.firstOrNull()?.cursor,
            nextKey = if (items.size < limit) null else items.last().cursor,
        )
    }

    private suspend fun prepend(
        library: LibraryAccess,
        key: MediaCursor,
        limit: Int,
    ): LoadResult<MediaCursor, GalleryMedia> {
        val items = before(library, key, limit)
        return LoadResult.Page(
            data = items,
            prevKey = if (items.size < limit) null else items.first().cursor,
            nextKey = items.lastOrNull()?.cursor,
        )
    }

    private suspend fun refresh(
        library: LibraryAccess,
        key: MediaCursor?,
        limit: Int,
    ): LoadResult<MediaCursor, GalleryMedia> {
        if (key == null) {
            val items = after(library, null, limit)
            return LoadResult.Page(
                data = items,
                prevKey = null,
                nextKey = if (items.size < limit) null else items.last().cursor,
            )
        }
        // At least one row on each side of the key, so an empty "before" always means the start.
        val size = limit.coerceAtLeast(2)
        val beforeLimit = size / 2
        val earlier = before(library, key, beforeLimit)
        val fromKeyLimit = size - earlier.size
        // Starting after the last earlier item includes the key's own row, if it still exists.
        val later = after(library, earlier.lastOrNull()?.cursor, fromKeyLimit)
        val items = earlier + later
        return LoadResult.Page(
            data = items,
            prevKey = if (earlier.size < beforeLimit) null else items.first().cursor,
            nextKey = if (later.size < fromKeyLimit) null else items.last().cursor,
        )
    }

    /** The item closest to the anchor; its cursor centres the next refresh. */
    override fun getRefreshKey(state: PagingState<MediaCursor, GalleryMedia>): MediaCursor? {
        val anchor = state.anchorPosition ?: return null
        return state.closestItemToPosition(anchor)?.cursor
    }
}

internal fun SortOrder.opposite(): SortOrder =
    when (this) {
        SortOrder.NEWEST_FIRST -> SortOrder.OLDEST_FIRST
        SortOrder.OLDEST_FIRST -> SortOrder.NEWEST_FIRST
    }
