package dev.myvault.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Update
import dev.myvault.core.database.entity.FolderEntity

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

    /** Keyset page ordered by [FolderEntity.nameKey]; pass "" for the first page. */
    @Query("SELECT * FROM folders WHERE nameKey > :afterNameKey ORDER BY nameKey ASC LIMIT :limit")
    suspend fun page(
        afterNameKey: String,
        limit: Int,
    ): List<FolderEntity>
}
