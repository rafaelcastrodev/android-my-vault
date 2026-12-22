package dev.myvault.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import dev.myvault.core.database.entity.AppSettingEntity

/** Preferences table (ADR 0019, D2): a handful of rows, read whole at every unlock. */
@Dao
interface AppSettingDao {
    @Query("SELECT * FROM app_settings")
    suspend fun all(): List<AppSettingEntity>

    @Upsert
    suspend fun put(setting: AppSettingEntity)
}
