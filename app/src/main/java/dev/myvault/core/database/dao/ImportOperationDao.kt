package dev.myvault.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Update
import dev.myvault.core.database.entity.ImportOperationEntity

@Dao
interface ImportOperationDao {
    @Insert
    suspend fun insert(operation: ImportOperationEntity)

    @Update
    suspend fun update(operation: ImportOperationEntity): Int

    @Query("SELECT * FROM import_operations WHERE id = :id")
    suspend fun get(id: String): ImportOperationEntity?

    /** Status codes must match `DatabaseConverters.IMPORT_STATUS_CODES` for terminal states. */
    @Query(
        "UPDATE import_operations SET sourceUri = NULL " +
            "WHERE sourceUri IS NOT NULL AND status IN ('COMPLETED', 'ORIGINAL_REMAINS', 'FAILED')",
    )
    suspend fun clearTerminalSourceUris(): Int
}
