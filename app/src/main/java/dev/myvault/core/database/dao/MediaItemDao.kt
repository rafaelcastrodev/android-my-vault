package dev.myvault.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import dev.myvault.core.database.entity.MediaItemEntity
import dev.myvault.domain.model.MediaStatus
import java.time.Instant

/** Physical names of one row, for storage maintenance (ADR 0010, D3). */
data class MediaObjectRow(
    val id: String,
    val objectName: String,
    val thumbnailName: String?,
    val status: MediaStatus,
)

/**
 * Keyset pagination over `(sortDate, id)`. For the first page pass a cursor
 * beyond every row (see `MediaKeyset` in the data layer).
 */
@Dao
interface MediaItemDao {
    @Insert
    suspend fun insert(item: MediaItemEntity)

    @Query("SELECT * FROM media_items WHERE id = :id")
    suspend fun get(id: String): MediaItemEntity?

    /** The item whose plaintext has this SHA-256 (unique index, schema v2). */
    @Query("SELECT * FROM media_items WHERE contentSha256 = :sha256")
    suspend fun findByContentSha256(sha256: ByteArray): MediaItemEntity?

    @Query("DELETE FROM media_items WHERE id = :id")
    suspend fun delete(id: String): Int

    /** Which of [names] are referenced as `objectName`; at most 500 per call (bound-parameter limit). */
    @Query("SELECT objectName FROM media_items WHERE objectName IN (:names)")
    suspend fun existingObjectNames(names: List<String>): List<String>

    /** Which of [names] are referenced as `thumbnailName`; at most 500 per call. */
    @Query("SELECT thumbnailName FROM media_items WHERE thumbnailName IN (:names)")
    suspend fun existingThumbnailNames(names: List<String>): List<String>

    /** Rows after [afterId] in id order, for a bounded scan of every item. Pass "" for the first page. */
    @Query("SELECT id, objectName, thumbnailName, status FROM media_items WHERE id > :afterId ORDER BY id LIMIT :limit")
    suspend fun objectRowsAfter(
        afterId: String,
        limit: Int,
    ): List<MediaObjectRow>

    @Query("SELECT EXISTS(SELECT 1 FROM media_items)")
    suspend fun hasAny(): Boolean

    @Query("UPDATE media_items SET status = :status WHERE id IN (:ids)")
    suspend fun updateStatus(
        ids: List<String>,
        status: MediaStatus,
    ): Int

    /**
     * Compare-and-set of the thumbnail (ADR 0013, D6): changes the row only if
     * it still holds [expected] (`IS` also matches `NULL`). Returns 1 or 0.
     */
    @Query("UPDATE media_items SET thumbnailName = :replacement WHERE id = :id AND thumbnailName IS :expected")
    suspend fun replaceThumbnailName(
        id: String,
        expected: String?,
        replacement: String,
    ): Int

    @Query("UPDATE media_items SET folderId = :folderId WHERE id IN (:ids)")
    suspend fun updateFolder(
        ids: List<String>,
        folderId: String?,
    ): Int

    @Query(
        "SELECT * FROM media_items WHERE (sortDate < :sortDate OR (sortDate = :sortDate AND id < :id)) " +
            "ORDER BY sortDate DESC, id DESC LIMIT :limit",
    )
    suspend fun pageAllDesc(
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>

    @Query(
        "SELECT * FROM media_items WHERE (sortDate > :sortDate OR (sortDate = :sortDate AND id > :id)) " +
            "ORDER BY sortDate ASC, id ASC LIMIT :limit",
    )
    suspend fun pageAllAsc(
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>

    @Query(
        "SELECT * FROM media_items WHERE folderId = :folderId " +
            "AND (sortDate < :sortDate OR (sortDate = :sortDate AND id < :id)) " +
            "ORDER BY sortDate DESC, id DESC LIMIT :limit",
    )
    suspend fun pageFolderDesc(
        folderId: String,
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>

    @Query(
        "SELECT * FROM media_items WHERE folderId = :folderId " +
            "AND (sortDate > :sortDate OR (sortDate = :sortDate AND id > :id)) " +
            "ORDER BY sortDate ASC, id ASC LIMIT :limit",
    )
    suspend fun pageFolderAsc(
        folderId: String,
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>

    @Query(
        "SELECT * FROM media_items WHERE folderId IS NULL " +
            "AND (sortDate < :sortDate OR (sortDate = :sortDate AND id < :id)) " +
            "ORDER BY sortDate DESC, id DESC LIMIT :limit",
    )
    suspend fun pageUnfiledDesc(
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>

    @Query(
        "SELECT * FROM media_items WHERE folderId IS NULL " +
            "AND (sortDate > :sortDate OR (sortDate = :sortDate AND id > :id)) " +
            "ORDER BY sortDate ASC, id ASC LIMIT :limit",
    )
    suspend fun pageUnfiledAsc(
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>
}
