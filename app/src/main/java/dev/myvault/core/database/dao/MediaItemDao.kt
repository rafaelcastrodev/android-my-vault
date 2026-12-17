package dev.myvault.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import dev.myvault.core.database.entity.MediaItemEntity
import java.time.Instant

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

    @Query("DELETE FROM media_items WHERE id = :id")
    suspend fun delete(id: String): Int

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
