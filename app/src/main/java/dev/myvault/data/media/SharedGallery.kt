package dev.myvault.data.media

import androidx.annotation.WorkerThread
import dev.myvault.core.storage.StorageException
import dev.myvault.domain.model.MediaKind
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** One item this app created in the device's gallery. [reference] never leaves the data layer. */
class SharedCopy(
    val reference: String,
) {
    override fun toString(): String = "SharedCopy"
}

/**
 * Typed failures of [SharedGallery]. Messages are fixed and no cause is
 * attached: the platform's own messages carry paths and URIs.
 */
sealed class SharedGalleryException(
    message: String,
) : IOException(message) {
    /** The gallery does not accept this MIME type. */
    class UnsupportedType : SharedGalleryException("Unsupported media type")

    /** Too many items already have this name. */
    class NameTaken : SharedGalleryException("No unique name available")

    class StorageFull : SharedGalleryException("Not enough storage space")

    class Failed : SharedGalleryException("Shared gallery error")
}

/**
 * The device's gallery as the export sees it (ADR 0021): the only place
 * outside the vault that ever receives decrypted content, and only for items
 * the user chose and confirmed. A copy is pending (closed to apps that only
 * have media access) from [insertPending] until [publish].
 *
 * Every call blocks. Failures are [SharedGalleryException].
 */
@WorkerThread
interface SharedGallery {
    /** @throws StorageException if [bytes] plus the reserve do not fit. */
    fun ensureSpace(bytes: Long)

    /**
     * Creates the pending item. Keep at most one pending item at a time: the
     * platform hands out the same row for two pending items with one name
     * created within the same second.
     */
    fun insertPending(
        displayName: String,
        mimeType: String,
        kind: MediaKind,
    ): SharedCopy

    /**
     * Runs [writer] over the item's file and returns once the bytes are
     * synced. Exceptions of [writer] itself propagate unchanged.
     */
    fun write(
        copy: SharedCopy,
        writer: (OutputStream) -> Unit,
    )

    fun open(copy: SharedCopy): InputStream

    /** Makes the item visible to other apps. */
    fun publish(copy: SharedCopy)

    /**
     * Whether the item is still published, opens, has [size] bytes and could
     * be synced after the rename of the publication (ADR 0021, E4). Any
     * failure is `false`.
     */
    fun confirm(
        copy: SharedCopy,
        size: Long,
    ): Boolean

    /** Deletes the item; `false` if it could not be deleted. Never throws. */
    fun delete(copy: SharedCopy): Boolean

    /** Deletes this app's pending items in the export folders, left by a process that died. Never throws. */
    fun deleteLeftovers()
}
