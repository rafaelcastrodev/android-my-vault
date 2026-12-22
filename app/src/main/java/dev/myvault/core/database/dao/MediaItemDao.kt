package dev.myvault.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import dev.myvault.core.database.entity.MediaItemEntity
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaStatus
import java.time.Instant

/** Physical names of one row, for storage maintenance (ADR 0010, D3). */
data class MediaObjectRow(
    val id: String,
    val objectName: String,
    val thumbnailName: String?,
    val status: MediaStatus,
)

/** Physical names of a row about to be deleted (ADR 0018, D1). */
data class MediaDeletionRow(
    val id: String,
    val objectName: String,
    val thumbnailName: String?,
)

/**
 * Keyset page queries (ADR 0014, D1). The cursor is compared as a row value,
 * `(sortDate, id) < (?, ?)`, which SQLite (SQLCipher 4.22, SQLite 3.55)
 * turns into a range search on the `(sortDate, id)` and
 * `(folderId, sortDate, id)` indexes. The earlier form
 * `sortDate < ? OR (sortDate = ? AND id < ?)` scanned the index from its
 * start (verified with `EXPLAIN QUERY PLAN` on the device). Shared with the
 * instrumented plan test, so the checked SQL is the SQL that runs.
 */
object MediaPageSql {
    private const val COLUMNS = "SELECT * FROM media_items WHERE "
    private const val BEFORE = "(sortDate, id) < (:sortDate, :id) ORDER BY sortDate DESC, id DESC LIMIT :limit"
    private const val AFTER = "(sortDate, id) > (:sortDate, :id) ORDER BY sortDate ASC, id ASC LIMIT :limit"

    const val ALL_DESC = COLUMNS + BEFORE
    const val ALL_ASC = COLUMNS + AFTER
    const val FOLDER_DESC = COLUMNS + "folderId = :folderId AND " + BEFORE
    const val FOLDER_ASC = COLUMNS + "folderId = :folderId AND " + AFTER
    const val UNFILED_DESC = COLUMNS + "folderId IS NULL AND " + BEFORE
    const val UNFILED_ASC = COLUMNS + "folderId IS NULL AND " + AFTER
    const val PHOTO_DESC = COLUMNS + "mediaKind = 'IMAGE' AND " + BEFORE
    const val PHOTO_ASC = COLUMNS + "mediaKind = 'IMAGE' AND " + AFTER

    /** Photo neighbours inside one folder or among unfiled items (ADR 0017, D4). */
    const val PHOTO_FOLDER_DESC = COLUMNS + "folderId = :folderId AND mediaKind = 'IMAGE' AND " + BEFORE
    const val PHOTO_FOLDER_ASC = COLUMNS + "folderId = :folderId AND mediaKind = 'IMAGE' AND " + AFTER
    const val PHOTO_UNFILED_DESC = COLUMNS + "folderId IS NULL AND mediaKind = 'IMAGE' AND " + BEFORE
    const val PHOTO_UNFILED_ASC = COLUMNS + "folderId IS NULL AND mediaKind = 'IMAGE' AND " + AFTER

    /** Counts for the folder list and titles (ADR 0017, D1/D2); searches on `(folderId, sortDate, id)`. */
    const val COUNT_FOLDER = "SELECT COUNT(*) FROM media_items WHERE folderId = :folderId"
    const val COUNT_UNFILED = "SELECT COUNT(*) FROM media_items WHERE folderId IS NULL"
    const val COUNT_ALL = "SELECT COUNT(*) FROM media_items"

    /** First step of deleting a folder, in the same transaction as the DELETE (ADR 0017). */
    const val UNFILE = "UPDATE media_items SET folderId = NULL WHERE folderId = :folderId"
}

/** One row of [MediaItemDao.countByKind]. */
data class MediaKindCount(
    val kind: MediaKind,
    val count: Int,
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

    @Query(MediaPageSql.PHOTO_DESC)
    suspend fun photoDesc(
        sortDate: Instant,
        id: String,
        limit: Int = 1,
    ): List<MediaItemEntity>

    @Query(MediaPageSql.PHOTO_ASC)
    suspend fun photoAsc(
        sortDate: Instant,
        id: String,
        limit: Int = 1,
    ): List<MediaItemEntity>

    @Query(MediaPageSql.PHOTO_FOLDER_DESC)
    suspend fun photoFolderDesc(
        folderId: String,
        sortDate: Instant,
        id: String,
        limit: Int = 1,
    ): List<MediaItemEntity>

    @Query(MediaPageSql.PHOTO_FOLDER_ASC)
    suspend fun photoFolderAsc(
        folderId: String,
        sortDate: Instant,
        id: String,
        limit: Int = 1,
    ): List<MediaItemEntity>

    @Query(MediaPageSql.PHOTO_UNFILED_DESC)
    suspend fun photoUnfiledDesc(
        sortDate: Instant,
        id: String,
        limit: Int = 1,
    ): List<MediaItemEntity>

    @Query(MediaPageSql.PHOTO_UNFILED_ASC)
    suspend fun photoUnfiledAsc(
        sortDate: Instant,
        id: String,
        limit: Int = 1,
    ): List<MediaItemEntity>

    @Query(MediaPageSql.COUNT_FOLDER)
    suspend fun countInFolder(folderId: String): Int

    @Query(MediaPageSql.COUNT_UNFILED)
    suspend fun countUnfiled(): Int

    @Query(MediaPageSql.COUNT_ALL)
    suspend fun countAll(): Int

    /** Makes every item of the folder unfiled; returns how many changed. */
    @Query(MediaPageSql.UNFILE)
    suspend fun unfile(folderId: String): Int

    /** The item whose plaintext has this SHA-256 (unique index, schema v2). */
    @Query("SELECT * FROM media_items WHERE contentSha256 = :sha256")
    suspend fun findByContentSha256(sha256: ByteArray): MediaItemEntity?

    /** Physical names of [ids], read before deleting them (ADR 0018, D1); at most 500 per call. */
    @Query("SELECT id, objectName, thumbnailName FROM media_items WHERE id IN (:ids)")
    suspend fun deletionRows(ids: List<String>): List<MediaDeletionRow>

    /** Deletes the rows of [ids]; at most 500 per call. Returns how many were deleted. */
    @Query("DELETE FROM media_items WHERE id IN (:ids)")
    suspend fun deleteIds(ids: List<String>): Int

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

    /** Items per kind for the settings screen (ADR 0019); one indexless scan, run in IO. */
    @Query("SELECT mediaKind AS kind, COUNT(*) AS count FROM media_items GROUP BY mediaKind")
    suspend fun countByKind(): List<MediaKindCount>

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

    @Query(MediaPageSql.ALL_DESC)
    suspend fun pageAllDesc(
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>

    @Query(MediaPageSql.ALL_ASC)
    suspend fun pageAllAsc(
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>

    @Query(MediaPageSql.FOLDER_DESC)
    suspend fun pageFolderDesc(
        folderId: String,
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>

    @Query(MediaPageSql.FOLDER_ASC)
    suspend fun pageFolderAsc(
        folderId: String,
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>

    @Query(MediaPageSql.UNFILED_DESC)
    suspend fun pageUnfiledDesc(
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>

    @Query(MediaPageSql.UNFILED_ASC)
    suspend fun pageUnfiledAsc(
        sortDate: Instant,
        id: String,
        limit: Int,
    ): List<MediaItemEntity>
}
