package dev.myvault.data.media

import androidx.room3.withWriteTransaction
import dev.myvault.core.database.VaultDatabase
import dev.myvault.core.database.entity.MediaItemEntity
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.data.common.IdGenerator
import dev.myvault.data.common.nowMillis
import dev.myvault.domain.model.ContentHash
import dev.myvault.domain.model.DeletedMedia
import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaPage
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.repository.FolderNotFoundException
import dev.myvault.domain.repository.MediaRepository
import dev.myvault.domain.repository.PageLimits
import java.time.Clock
import java.time.Instant

class RoomMediaRepository(
    private val database: VaultDatabase,
    private val clock: Clock = Clock.systemUTC(),
    private val ids: IdGenerator = IdGenerator.RandomUuid,
) : MediaRepository {
    private val dao = database.mediaItemDao()
    private val folderDao = database.folderDao()

    override suspend fun add(item: NewMediaItem): MediaItem {
        require(item.fileSize >= 0) { "fileSize must not be negative" }
        require(VaultStorageLayout.isValidName(item.objectName)) { "Invalid object name" }
        require(item.thumbnailName == null || VaultStorageLayout.isValidName(item.thumbnailName)) {
            "Invalid thumbnail name"
        }
        val sha256 = item.contentSha256
        require(sha256 == null || sha256.size == SHA256_BYTES) { "contentSha256 must have $SHA256_BYTES bytes" }
        val importedAt = clock.nowMillis()
        // Stored precision is milliseconds; truncate so the returned item matches the row.
        val originalDate = item.originalDate?.let { Instant.ofEpochMilli(it.toEpochMilli()) }
        val entity =
            MediaItemEntity(
                id = ids.next(),
                folderId = item.folderId,
                objectName = item.objectName,
                thumbnailName = item.thumbnailName,
                mimeType = item.mimeType,
                mediaKind = item.kind,
                fileSize = item.fileSize,
                originalDate = originalDate,
                importedAt = importedAt,
                sortDate = originalDate ?: importedAt,
                durationMs = item.durationMs,
                width = item.width,
                height = item.height,
                encryptionVersion = item.encryptionVersion,
                status = item.status,
                contentSha256 = sha256,
            )
        return database.withWriteTransaction {
            if (item.folderId != null && !folderDao.exists(item.folderId)) throw FolderNotFoundException()
            dao.insert(entity)
            entity.toDomain()
        }
    }

    override suspend fun get(id: String): MediaItem? = dao.get(id)?.toDomain()

    override suspend fun photoNeighbor(
        order: SortOrder,
        after: MediaCursor,
        scope: MediaScope,
    ): MediaItem? {
        val newest = order == SortOrder.NEWEST_FIRST
        val rows =
            when (scope) {
                MediaScope.All -> {
                    if (newest) dao.photoDesc(after.sortDate, after.id) else dao.photoAsc(after.sortDate, after.id)
                }

                MediaScope.Unfiled -> {
                    if (newest) {
                        dao.photoUnfiledDesc(after.sortDate, after.id)
                    } else {
                        dao.photoUnfiledAsc(after.sortDate, after.id)
                    }
                }

                is MediaScope.InFolder -> {
                    if (newest) {
                        dao.photoFolderDesc(scope.folderId, after.sortDate, after.id)
                    } else {
                        dao.photoFolderAsc(scope.folderId, after.sortDate, after.id)
                    }
                }
            }
        return rows.firstOrNull()?.toDomain()
    }

    override suspend fun count(scope: MediaScope): Int =
        when (scope) {
            MediaScope.All -> dao.countAll()
            MediaScope.Unfiled -> dao.countUnfiled()
            is MediaScope.InFolder -> dao.countInFolder(scope.folderId)
        }

    override suspend fun findByContentSha256(sha256: ByteArray): MediaItem? {
        require(sha256.size == SHA256_BYTES) { "sha256 must have $SHA256_BYTES bytes" }
        return dao.findByContentSha256(sha256)?.toDomain()
    }

    override suspend fun replaceThumbnail(
        id: String,
        expected: String?,
        replacement: String,
    ): Boolean {
        require(VaultStorageLayout.isValidName(replacement)) { "Invalid thumbnail name" }
        return dao.replaceThumbnailName(id, expected, replacement) == 1
    }

    override suspend fun delete(ids: Collection<String>): List<DeletedMedia> {
        if (ids.isEmpty()) return emptyList()
        val distinct = ids.distinct()
        return database.withWriteTransaction {
            distinct.chunked(WRITE_CHUNK_SIZE).flatMap { chunk ->
                // Read and delete in the same transaction: a thumbnail repaired meanwhile is the one returned.
                val rows = dao.deletionRows(chunk)
                dao.deleteIds(chunk)
                rows.map { DeletedMedia(it.id, it.objectName, it.thumbnailName) }
            }
        }
    }

    override suspend fun move(
        ids: Collection<String>,
        folderId: String?,
    ): Int {
        if (ids.isEmpty()) return 0
        val distinct = ids.distinct()
        return database.withWriteTransaction {
            if (folderId != null && !folderDao.exists(folderId)) throw FolderNotFoundException()
            distinct.chunked(WRITE_CHUNK_SIZE).sumOf { chunk -> dao.updateFolder(chunk, folderId) }
        }
    }

    override suspend fun listPage(
        scope: MediaScope,
        order: SortOrder,
        limit: Int,
        after: MediaCursor?,
    ): MediaPage {
        PageLimits.requireValid(limit)
        val cursor = after ?: MediaKeyset.start(order)
        val rows =
            when (order) {
                SortOrder.NEWEST_FIRST -> {
                    when (scope) {
                        MediaScope.All -> dao.pageAllDesc(cursor.sortDate, cursor.id, limit)
                        MediaScope.Unfiled -> dao.pageUnfiledDesc(cursor.sortDate, cursor.id, limit)
                        is MediaScope.InFolder -> dao.pageFolderDesc(scope.folderId, cursor.sortDate, cursor.id, limit)
                    }
                }

                SortOrder.OLDEST_FIRST -> {
                    when (scope) {
                        MediaScope.All -> dao.pageAllAsc(cursor.sortDate, cursor.id, limit)
                        MediaScope.Unfiled -> dao.pageUnfiledAsc(cursor.sortDate, cursor.id, limit)
                        is MediaScope.InFolder -> dao.pageFolderAsc(scope.folderId, cursor.sortDate, cursor.id, limit)
                    }
                }
            }
        val items = rows.map { it.toDomain() }
        val next = if (items.size == limit) items.last().let { MediaCursor(it.sortDate, it.id) } else null
        return MediaPage(items, next)
    }

    private companion object {
        const val SHA256_BYTES = 32

        /** Ids per statement of a move or a delete; stays below SQLite's bound-parameter limit. */
        const val WRITE_CHUNK_SIZE = 500
    }
}

/** First-page cursors placed beyond every stored row. */
internal object MediaKeyset {
    fun start(order: SortOrder): MediaCursor =
        when (order) {
            // Every UUID sorts below "~" and above "".
            SortOrder.NEWEST_FIRST -> MediaCursor(Instant.ofEpochMilli(Long.MAX_VALUE), "~")

            SortOrder.OLDEST_FIRST -> MediaCursor(Instant.ofEpochMilli(Long.MIN_VALUE), "")
        }
}

internal fun MediaItemEntity.toDomain(): MediaItem =
    MediaItem(
        id = id,
        folderId = folderId,
        objectName = objectName,
        thumbnailName = thumbnailName,
        mimeType = mimeType,
        kind = mediaKind,
        fileSize = fileSize,
        originalDate = originalDate,
        importedAt = importedAt,
        durationMs = durationMs,
        width = width,
        height = height,
        encryptionVersion = encryptionVersion,
        status = status,
        contentSha256 = contentSha256?.let(::ContentHash),
    )
