package dev.myvault.core.database.entity

import androidx.room3.Entity
import androidx.room3.PrimaryKey

/**
 * One preference of the vault (schema v3, ADR 0019 D2): a fixed key and an
 * explicit code as value. Unknown keys and codes are ignored on read, so a
 * later version can add entries without a migration.
 */
@Entity(tableName = "app_settings")
data class AppSettingEntity(
    @PrimaryKey val key: String,
    val value: String,
)
