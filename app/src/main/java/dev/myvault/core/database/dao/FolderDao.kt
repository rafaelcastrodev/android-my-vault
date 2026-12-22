package dev.myvault.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Update
import dev.myvault.core.database.entity.FolderEntity
import java.time.Instant

/** One folder and how many media items reference it (ADR 0017, D2). */
data class FolderCountRow(
    val id: String,
    val name: String,
    val nameKey: String,
    val createdAt: Instant,
    val updatedAt: Instant,
    val itemCount: Int,
) {
    override fun toString(): String = "FolderCountRow(count=$itemCount)"
}

/**
 * Keyset pages of folders by `nameKey` with a correlated `COUNT` per row
 * (ADR 0017, D2). The outer query is a range search on the unique `nameKey`
 * index and each count a search on `(folderId, sortDate, id)`; checked with
 * `EXPLAIN QUERY PLAN` by the instrumented plan test, which uses these
 * constants.
 */
object FolderPageSql {
    private const val SELECT =
        "SELECT f.id AS id, f.name AS name, f.nameKey AS nameKey, f.createdAt AS createdAt, " +
            "f.updatedAt AS updatedAt, " +
            "(SELECT COUNT(*) FROM media_items m WHERE m.folderId = f.id) AS itemCount " +
            "FROM folders f WHERE "

    const val AFTER = SELECT + "f.nameKey > :nameKey ORDER BY f.nameKey ASC LIMIT :limit"
    const val BEFORE = SELECT + "f.nameKey < :nameKey ORDER BY f.nameKey DESC LIMIT :limit"
}

@Dao
interface FolderDao {
    @Insert
    suspend fun insert(folder: FolderEntity)

    @Update
    suspend fun update(folder: FolderEntity): Int

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun get(id: String): FolderEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM folders WHERE id = :id)")
    suspend fun exists(id: String): Boolean

    @Query("SELECT * FROM folders WHERE nameKey = :nameKey")
    suspend fun findByNameKey(nameKey: String): FolderEntity?

    /** Folders after [nameKey] in name order with their counts; pass "" for the first page. */
    @Query(FolderPageSql.AFTER)
    suspend fun summariesAfter(
        nameKey: String,
        limit: Int,
    ): List<FolderCountRow>

    /** Folders before [nameKey] in name order with their counts, nearest first. */
    @Query(FolderPageSql.BEFORE)
    suspend fun summariesBefore(
        nameKey: String,
        limit: Int,
    ): List<FolderCountRow>

    /** Keyset page ordered by [FolderEntity.nameKey]; pass "" for the first page. */
    @Query("SELECT * FROM folders WHERE nameKey > :afterNameKey ORDER BY nameKey ASC LIMIT :limit")
    suspend fun page(
        afterNameKey: String,
        limit: Int,
    ): List<FolderEntity>
}
