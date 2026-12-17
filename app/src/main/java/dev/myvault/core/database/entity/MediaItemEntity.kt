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
 * use an index; `id` breaks ties. [contentSha256] (schema v2, ADR 0011 D6) is
 * the plaintext SHA-256 validated by the object store; unique, so the same
 * content is stored once (D5). Rows from schema v1 have no hash.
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
        Index(value = ["contentSha256"], unique = true),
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
    val contentSha256: ByteArray?,
)
