package dev.myvault.data.media

import androidx.room3.withWriteTransaction
import dev.myvault.core.database.VaultDatabase
import dev.myvault.core.database.entity.MediaItemEntity
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.data.common.IdGenerator
import dev.myvault.data.common.nowMillis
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
    private val objectNames: ObjectNameGenerator = ObjectNameGenerator(),
    private val clock: Clock = Clock.systemUTC(),
    private val ids: IdGenerator = IdGenerator.RandomUuid,
) : MediaRepository {
    private val dao = database.mediaItemDao()
    private val folderDao = database.folderDao()

    override suspend fun add(item: NewMediaItem): MediaItem {
        require(item.fileSize >= 0) { "fileSize must not be negative" }
        val importedAt = clock.nowMillis()
        // Stored precision is milliseconds; truncate so the returned item matches the row.
        val originalDate = item.originalDate?.let { Instant.ofEpochMilli(it.toEpochMilli()) }
        val entity =
            MediaItemEntity(
                id = ids.next(),
                folderId = item.folderId,
                objectName = objectNames.next(),
                thumbnailName = if (item.hasThumbnail) objectNames.next() else null,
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
            )
        return database.withWriteTransaction {
            if (item.folderId != null && !folderDao.exists(item.folderId)) throw FolderNotFoundException()
            dao.insert(entity)
            entity.toDomain()
        }
    }

    override suspend fun get(id: String): MediaItem? = dao.get(id)?.toDomain()

    override suspend fun remove(id: String): Boolean = dao.delete(id) > 0

    override suspend fun move(
        ids: Collection<String>,
        folderId: String?,
    ): Int {
        if (ids.isEmpty()) return 0
        val distinct = ids.distinct()
        return database.withWriteTransaction {
            if (folderId != null && !folderDao.exists(folderId)) throw FolderNotFoundException()
            distinct.chunked(MOVE_CHUNK_SIZE).sumOf { chunk -> dao.updateFolder(chunk, folderId) }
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
        /** Stays below SQLite's bound-parameter limit. */
        const val MOVE_CHUNK_SIZE = 500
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
    )
