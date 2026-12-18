package dev.myvault.domain.model

/**
 * What the UI asks the image loader for (ADR 0013): the item and the
 * thumbnail name it knew. The name may be stale or `null`; the loader then
 * rebuilds the thumbnail from the content object (D6). [toString] leaves
 * the identifiers out (spec 2.5).
 */
data class ThumbnailRef(
    val itemId: String,
    val kind: MediaKind,
    val thumbnailName: String?,
) {
    override fun toString(): String = "ThumbnailRef(kind=$kind)"
}

/** The thumbnail reference of a listed item. */
val MediaItem.thumbnail: ThumbnailRef get() = ThumbnailRef(id, kind, thumbnailName)
