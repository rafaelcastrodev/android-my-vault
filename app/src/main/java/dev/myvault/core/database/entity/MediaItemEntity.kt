package dev.myvault.core.database.entity

import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaStatus
import java.time.Instant

/**
 * [sortDate] is stored (= `originalDate ?: importedAt`) so keyset paging can
 * use an index; `id` breaks ties.
 */
@Entity(
    tableName = "media_items",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["objectName"], unique = true),
        Index(value = ["thumbnailName"], unique = true),
        Index(value = ["sortDate", "id"]),
        Index(value = ["folderId", "sortDate", "id"]),
    ],
)
data class MediaItemEntity(
    @PrimaryKey val id: String,
    val folderId: String?,
    val objectName: String,
    val thumbnailName: String?,
    val mimeType: String,
    val mediaKind: MediaKind,
    val fileSize: Long,
    val originalDate: Instant?,
    val importedAt: Instant,
    val sortDate: Instant,
    val durationMs: Long?,
    val width: Int?,
    val height: Int?,
    val encryptionVersion: Int,
    val status: MediaStatus,
)
