package dev.myvault.core.database.entity

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import java.time.Instant

/**
 * [nameKey] is the case-insensitive uniqueness key (Unicode lowercase of the
 * NFC name). SQLite `NOCASE` only folds ASCII, so it cannot enforce the rule
 * for accented names.
 */
@Entity(
    tableName = "folders",
    indices = [Index(value = ["nameKey"], unique = true)],
)
data class FolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val nameKey: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)
