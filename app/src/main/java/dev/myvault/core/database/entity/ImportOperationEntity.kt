package dev.myvault.core.database.entity

import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import dev.myvault.domain.model.ImportStatus
import java.time.Instant

@Entity(
    tableName = "import_operations",
    foreignKeys = [
        ForeignKey(
            entity = MediaItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["mediaItemId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["mediaItemId"]),
        Index(value = ["status"]),
    ],
)
data class ImportOperationEntity(
    @PrimaryKey val id: String,
    val sourceUri: String?,
    val mediaItemId: String?,
    val status: ImportStatus,
    val createdAt: Instant,
    val updatedAt: Instant,
    val errorCode: String?,
)
