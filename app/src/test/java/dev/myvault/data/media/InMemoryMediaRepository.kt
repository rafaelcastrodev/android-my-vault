package dev.myvault.data.media

import dev.myvault.domain.model.DeletedMedia
import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaPage
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.repository.FolderNotFoundException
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

    /** Thrown by [move] while set. */
    @Volatile var moveFailure: Exception? = null

    /** Whether a folder exists; a move into a missing folder fails like the Room repository. */
    var folderExists: (String) -> Boolean = { true }

    /** Called after every committed write, like Room's invalidation tracker. */
    var onWrite: () -> Unit = {}

    /** Ids passed to each [move] call, in order. */
    val moves = mutableListOf<Pair<Set<String>, String?>>()

    private val byDisplayOrder = compareBy<MediaItem>({ it.sortDate }, { it.id })

    fun put(item: MediaItem) {
        synchronized(rows) { rows[item.id] = item }
        onWrite()
    }

    fun folderOf(id: String): String? = synchronized(rows) { rows[id]?.folderId }

    /** Unfiles every item of [folderId] (first step of deleting a folder). */
    fun unfile(folderId: String): Int =
        synchronized(rows) {
            val inFolder = rows.values.filter { it.folderId == folderId }
            inFolder.forEach { rows[it.id] = it.copy(folderId = null) }
            inFolder.size
        }

    private fun MediaItem.inScope(scope: MediaScope): Boolean =
        when (scope) {
            MediaScope.All -> true
            MediaScope.Unfiled -> folderId == null
            is MediaScope.InFolder -> folderId == scope.folderId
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
        val inScope = ordered(order).filter { it.inScope(scope) }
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

    /** Thrown by [delete] while set; nothing is deleted, like a rolled-back transaction. */
    @Volatile var deleteFailure: Exception? = null

    /** Ids passed to each [delete] call, in order. */
    val deletes = mutableListOf<Set<String>>()

    override suspend fun delete(ids: Collection<String>): List<DeletedMedia> {
        deleteFailure?.let { throw it }
        val deleted =
            synchronized(rows) {
                deletes += ids.toSet()
                ids.distinct().mapNotNull { id ->
                    rows.remove(id)?.let { DeletedMedia(it.id, it.objectName, it.thumbnailName) }
                }
            }
        onWrite()
        return deleted
    }

    /** Test shorthand for deleting one record. */
    suspend fun remove(id: String): Boolean = delete(listOf(id)).isNotEmpty()

    override suspend fun move(
        ids: Collection<String>,
        folderId: String?,
    ): Int {
        moveFailure?.let { throw it }
        if (folderId != null && !folderExists(folderId)) throw FolderNotFoundException()
        val moved =
            synchronized(rows) {
                moves += ids.toSet() to folderId
                ids.count { id -> rows[id]?.let { rows[id] = it.copy(folderId = folderId) } != null }
            }
        onWrite()
        return moved
    }

    override suspend fun count(scope: MediaScope): Int = synchronized(rows) { rows.values.count { it.inScope(scope) } }

    override suspend fun get(id: String): MediaItem? = synchronized(rows) { rows[id] }

    override suspend fun photoNeighbor(
        order: SortOrder,
        after: MediaCursor,
        scope: MediaScope,
    ): MediaItem? =
        ordered(order).firstOrNull {
            val comparison =
                compareValuesBy(it, media(after.id, after.sortDate), { row -> row.sortDate }, { row -> row.id })
            it.kind == MediaKind.IMAGE &&
                it.inScope(scope) &&
                if (order == SortOrder.NEWEST_FIRST) comparison < 0 else comparison > 0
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
