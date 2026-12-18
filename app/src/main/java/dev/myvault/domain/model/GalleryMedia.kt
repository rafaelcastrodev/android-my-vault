package dev.myvault.domain.model

import java.time.Instant

/**
 * What the gallery grid shows of one item (ADR 0014, D4): no physical
 * object name, MIME type, size or folder. [date] is the ordering date
 * (`originalDate ?: importedAt`) and, with [id], the keyset cursor.
 * [toString] leaves the identifiers out (spec 2.5).
 */
data class GalleryMedia(
    val id: String,
    val kind: MediaKind,
    val thumbnail: ThumbnailRef,
    val date: Instant,
    val durationMs: Long?,
    /** The record has no readable content object (ADR 0010, D3): shown with the error icon. */
    val isBroken: Boolean,
) {
    val cursor: MediaCursor get() = MediaCursor(date, id)

    override fun toString(): String = "GalleryMedia(kind=$kind, broken=$isBroken)"
}

fun MediaItem.toGalleryMedia(): GalleryMedia =
    GalleryMedia(
        id = id,
        kind = kind,
        thumbnail = thumbnail,
        date = sortDate,
        durationMs = durationMs,
        isBroken = status == MediaStatus.ERROR,
    )
