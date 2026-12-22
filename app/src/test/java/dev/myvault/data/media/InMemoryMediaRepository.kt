package dev.myvault.data.media

import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaPage
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.repository.MediaRepository
import dev.myvault.domain.repository.PageLimits
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keyset listing with the same semantics as the DAO's row-value queries:
 * `(sortDate, id)` strictly after the cursor in the requested order.
 * Counts page queries so tests can prove that nothing was read.
 */
class InMemoryMediaRepository : MediaRepository {
    private val rows = linkedMapOf<String, MediaItem>()
    val pageQueries = AtomicInteger()

    /** Thrown by the next page queries while set. */
    @Volatile var failure: Exception? = null

    private val byDisplayOrder = compareBy<MediaItem>({ it.sortDate }, { it.id })

    fun put(item: MediaItem) {
        synchronized(rows) { rows[item.id] = item }
    }

    fun ordered(order: SortOrder = SortOrder.NEWEST_FIRST): List<MediaItem> =
        synchronized(rows) {
            rows.values.sortedWith(if (order == SortOrder.OLDEST_FIRST) byDisplayOrder else byDisplayOrder.reversed())
        }

    override suspend fun listPage(
        scope: MediaScope,
        order: SortOrder,
        limit: Int,
        after: MediaCursor?,
    ): MediaPage {
        PageLimits.requireValid(limit)
        pageQueries.incrementAndGet()
        failure?.let { throw it }
        val inScope =
            ordered(order).filter {
                when (scope) {
                    MediaScope.All -> true
                    MediaScope.Unfiled -> it.folderId == null
                    is MediaScope.InFolder -> it.folderId == scope.folderId
                }
            }
        val afterCursor =
            if (after == null) {
                inScope
            } else {
                inScope.filter {
                    val cmp =
                        compareValuesBy(
                            it,
                            media(after.id, after.sortDate),
                            { item -> item.sortDate },
                            { item -> item.id },
                        )
                    if (order == SortOrder.NEWEST_FIRST) cmp < 0 else cmp > 0
                }
            }
        val items = afterCursor.take(limit)
        return MediaPage(items, if (items.size == limit) MediaCursor(items.last().sortDate, items.last().id) else null)
    }

    override suspend fun remove(id: String): Boolean = synchronized(rows) { rows.remove(id) != null }

    override suspend fun move(
        ids: Collection<String>,
        folderId: String?,
    ): Int =
        synchronized(rows) {
            ids.count { id -> rows[id]?.let { rows[id] = it.copy(folderId = folderId) } != null }
        }

    override suspend fun get(id: String): MediaItem? = synchronized(rows) { rows[id] }

    override suspend fun photoNeighbor(
        order: SortOrder,
        after: MediaCursor,
    ): MediaItem? =
        ordered(order).firstOrNull {
            val comparison =
                compareValuesBy(it, media(after.id, after.sortDate), { row -> row.sortDate }, { row -> row.id })
            it.kind == MediaKind.IMAGE && if (order == SortOrder.NEWEST_FIRST) comparison < 0 else comparison > 0
        }

    override suspend fun add(item: NewMediaItem): MediaItem = throw UnsupportedOperationException()

    override suspend fun findByContentSha256(sha256: ByteArray): MediaItem? = throw UnsupportedOperationException()

    override suspend fun replaceThumbnail(
        id: String,
        expected: String?,
        replacement: String,
    ): Boolean = throw UnsupportedOperationException()
}

/** A metadata-only item; the physical names derive from [id]. */
fun media(
    id: String,
    sortDate: Instant,
    kind: MediaKind = MediaKind.IMAGE,
    folderId: String? = null,
    durationMs: Long? = null,
    status: MediaStatus = MediaStatus.READY,
    thumbnailName: String? = "t$id",
): MediaItem =
    MediaItem(
        id = id,
        folderId = folderId,
        objectName = "o$id",
        thumbnailName = thumbnailName,
        mimeType = if (kind == MediaKind.VIDEO) "video/mp4" else "image/jpeg",
        kind = kind,
        fileSize = 1,
        originalDate = sortDate,
        importedAt = sortDate,
        durationMs = durationMs,
        width = null,
        height = null,
        encryptionVersion = 1,
        status = status,
    )
