package dev.myvault.domain.model

import java.security.MessageDigest
import java.time.Instant

enum class MediaKind { IMAGE, VIDEO }

enum class MediaStatus { READY, ERROR }

/**
 * Metadata of one encrypted media object. No original file name, path or URI
 * is stored: [objectName] and [thumbnailName] are random identifiers.
 */
data class MediaItem(
    val id: String,
    val folderId: String?,
    val objectName: String,
    val thumbnailName: String?,
    val mimeType: String,
    val kind: MediaKind,
    val fileSize: Long,
    val originalDate: Instant?,
    val importedAt: Instant,
    val durationMs: Long?,
    val width: Int?,
    val height: Int?,
    val encryptionVersion: Int,
    val status: MediaStatus,
    /** Plaintext SHA-256 checked by the export (ADR 0021); `null` for rows that came from schema v1. */
    val contentSha256: ContentHash? = null,
) {
    /** Gallery ordering date: original date when known, import date otherwise. */
    val sortDate: Instant get() = originalDate ?: importedAt
}

/** SHA-256 of a plaintext, compared by value; [toString] never shows it. */
class ContentHash(
    bytes: ByteArray,
) {
    private val value = bytes.copyOf()

    fun matches(other: ByteArray): Boolean = MessageDigest.isEqual(value, other)

    override fun equals(other: Any?): Boolean = other is ContentHash && matches(other.value)

    override fun hashCode(): Int = value.contentHashCode()

    override fun toString(): String = "ContentHash"
}

/**
 * Fields supplied by the caller when registering a media item. The physical
 * names come from the object store's reservations (ADR 0010, ADR 0011): the
 * objects are written before the row, under these exact names.
 *
 * @param contentSha256 plaintext SHA-256 validated by the object store (32 bytes), unique.
 */
class NewMediaItem(
    val folderId: String?,
    val objectName: String,
    val thumbnailName: String?,
    contentSha256: ByteArray?,
    val mimeType: String,
    val kind: MediaKind,
    val fileSize: Long,
    val originalDate: Instant?,
    val durationMs: Long?,
    val width: Int?,
    val height: Int?,
    val encryptionVersion: Int,
    val status: MediaStatus = MediaStatus.READY,
) {
    private val hash: ByteArray? = contentSha256?.copyOf()

    val contentSha256: ByteArray? get() = hash?.copyOf()

    override fun toString(): String = "NewMediaItem(kind=$kind, size=$fileSize)"
}

/** Which media a listing covers. */
sealed interface MediaScope {
    /** Every item, regardless of folder ("Todas as mídias"). */
    data object All : MediaScope

    /** Items without a folder. */
    data object Unfiled : MediaScope

    data class InFolder(
        val folderId: String,
    ) : MediaScope
}

enum class SortOrder { NEWEST_FIRST, OLDEST_FIRST }

/** Keyset cursor: the last item of the previous page. */
data class MediaCursor(
    val sortDate: Instant,
    val id: String,
)

data class MediaPage(
    val items: List<MediaItem>,
    val next: MediaCursor?,
)
