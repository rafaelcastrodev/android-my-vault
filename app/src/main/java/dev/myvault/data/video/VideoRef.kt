package dev.myvault.data.video

import java.io.IOException

/** Private navigation state for the player route (ADR 0016, D4); never serialized or placed in saved state. */
class VideoRef(
    val id: String,
) {
    override fun equals(other: Any?): Boolean = other is VideoRef && other.id == id

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "VideoRef"
}

/** What the player tells the user; both messages are generic (ADR 0016). */
enum class VideoFailure {
    /** No decoder, container or supported video track for this file on this device. */
    UNSUPPORTED,

    /** Missing object, failed authentication, storage error or any other read failure. */
    UNREADABLE,
}

/**
 * The vault locked (or the generation changed) while a video was open. Never
 * retried (ADR 0016); carries no detail.
 */
class VideoSessionClosedException : IOException("Vault session closed")
