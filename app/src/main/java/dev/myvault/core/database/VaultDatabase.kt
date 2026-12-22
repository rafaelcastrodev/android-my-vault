package dev.myvault.core.database

import androidx.room3.ColumnTypeConverters
import androidx.room3.Database
import androidx.room3.RoomDatabase
import dev.myvault.core.database.dao.AppSettingDao
import dev.myvault.core.database.dao.FolderDao
import dev.myvault.core.database.dao.ImportOperationDao
import dev.myvault.core.database.dao.MediaItemDao
import dev.myvault.core.database.entity.AppSettingEntity
import dev.myvault.core.database.entity.FolderEntity
import dev.myvault.core.database.entity.ImportOperationEntity
import dev.myvault.core.database.entity.MediaItemEntity

/**
 * Metadata database, encrypted as a whole by SQLCipher (ADR 0007). Open it
 * only through [VaultDatabaseFactory].
 */
@Database(
    entities = [FolderEntity::class, MediaItemEntity::class, ImportOperationEntity::class, AppSettingEntity::class],
    version = VaultDatabase.VERSION,
    exportSchema = true,
)
@ColumnTypeConverters(DatabaseConverters::class)
abstract class VaultDatabase : RoomDatabase() {
    abstract fun folderDao(): FolderDao

    abstract fun mediaItemDao(): MediaItemDao

    abstract fun importOperationDao(): ImportOperationDao

    abstract fun appSettingDao(): AppSettingDao

    companion object {
        const val VERSION = 3
    }
}
