package dev.myvault.data.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.core.net.toUri
import dev.myvault.core.storage.ErrnoStorageErrorClassifier
import dev.myvault.core.storage.SpacePolicy
import dev.myvault.core.storage.StorageErrorClassifier
import dev.myvault.core.storage.StorageManagerSpaceProbe
import dev.myvault.domain.model.MediaKind
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * [SharedGallery] over MediaStore, with no storage permission (ADR 0021,
 * E1/E2): photos in `Pictures/Exportados`, videos in `Movies/Exportados`, on
 * the primary shared volume. The app only touches items it created. Nothing
 * is logged.
 */
class MediaStoreSharedGallery(
    private val context: Context,
    private val errors: StorageErrorClassifier = ErrnoStorageErrorClassifier,
) : SharedGallery {
    private val resolver: ContentResolver get() = context.contentResolver

    /** Null when the shared volume is not mounted: every export then fails without writing. */
    private val space: SpacePolicy? by lazy {
        context
            .getSystemService(StorageManager::class.java)
            .primaryStorageVolume
            .directory
            ?.let { SpacePolicy(StorageManagerSpaceProbe(context, it)) }
    }

    override fun ensureSpace(bytes: Long) {
        (space ?: throw SharedGalleryException.Failed()).ensureSpace(bytes)
    }

    override fun insertPending(
        displayName: String,
        mimeType: String,
        kind: MediaKind,
    ): SharedCopy {
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folderOf(kind))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        val uri =
            try {
                resolver.insert(collectionOf(kind), values)
            } catch (_: IllegalArgumentException) {
                // "Unsupported MIME type", or a type of the other collection (checked on the reference device).
                throw SharedGalleryException.UnsupportedType()
            } catch (_: IllegalStateException) {
                // "Failed to build unique file" after 32 items with one name (checked on the reference device).
                throw SharedGalleryException.NameTaken()
            } catch (_: RuntimeException) {
                throw SharedGalleryException.Failed()
            } ?: throw SharedGalleryException.Failed()
        return SharedCopy(uri.toString())
    }

    override fun write(
        copy: SharedCopy,
        writer: (OutputStream) -> Unit,
    ) {
        val descriptor = descriptor(copy, "wt")
        var written = false
        try {
            writer(GuardedOutput(FileOutputStream(descriptor.fileDescriptor)))
            guard { descriptor.fileDescriptor.sync() }
            written = true
        } finally {
            try {
                descriptor.close()
            } catch (e: IOException) {
                // After a failure the original error matters; the item is deleted next.
                if (written) throw translate(e)
            }
        }
    }

    override fun open(copy: SharedCopy): InputStream =
        guard { resolver.openInputStream(copy.uri) } ?: throw SharedGalleryException.Failed()

    override fun publish(copy: SharedCopy) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        if (guard { resolver.update(copy.uri, values, null, null) } != 1) throw SharedGalleryException.Failed()
    }

    override fun confirm(
        copy: SharedCopy,
        size: Long,
    ): Boolean =
        try {
            // A lookup by id also returns trashed items, so both flags are read.
            val flags = arrayOf(MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.IS_TRASHED)
            val visible =
                resolver.query(copy.uri, flags, null, null, null)?.use {
                    it.moveToFirst() && it.getInt(0) == 0 && it.getInt(1) == 0
                } == true
            visible &&
                descriptor(copy, "r").use {
                    it.fileDescriptor.sync()
                    it.statSize == size
                }
        } catch (_: IOException) {
            false
        } catch (_: RuntimeException) {
            false
        }

    override fun delete(copy: SharedCopy): Boolean = delete(copy.uri)

    override fun deleteLeftovers() {
        for (kind in MediaKind.entries) {
            val collection = collectionOf(kind)
            try {
                pendingIds(collection, kind).forEach { delete(ContentUris.withAppendedId(collection, it)) }
            } catch (_: RuntimeException) {
                // Tried again when the next process starts; the system also expires pending items.
            }
        }
    }

    private fun pendingIds(
        collection: Uri,
        kind: MediaKind,
    ): List<Long> {
        val query =
            Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
                putString(
                    ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                )
                putStringArray(
                    ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                    arrayOf(context.packageName, folderOf(kind)),
                )
            }
        return resolver
            .query(collection, arrayOf(MediaStore.MediaColumns._ID), query, null)
            ?.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }
            .orEmpty()
    }

    private fun delete(uri: Uri): Boolean =
        try {
            resolver.delete(uri, null, null) == 1
        } catch (_: RuntimeException) {
            false
        }

    private fun descriptor(
        copy: SharedCopy,
        mode: String,
    ): ParcelFileDescriptor =
        guard { resolver.openFileDescriptor(copy.uri, mode) } ?: throw SharedGalleryException.Failed()

    private inline fun <T> guard(block: () -> T): T =
        try {
            block()
        } catch (e: IOException) {
            throw translate(e)
        } catch (_: RuntimeException) {
            throw SharedGalleryException.Failed()
        }

    private fun translate(error: IOException): SharedGalleryException =
        when {
            error is SharedGalleryException -> error
            errors.isOutOfSpace(error) -> SharedGalleryException.StorageFull()
            else -> SharedGalleryException.Failed()
        }

    private val SharedCopy.uri: Uri get() = reference.toUri()

    /** Translates only the file's own errors, so the writer's (the vault's) stay distinguishable. */
    private inner class GuardedOutput(
        private val file: OutputStream,
    ) : OutputStream() {
        override fun write(b: Int) = guard { file.write(b) }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) = guard { file.write(b, off, len) }
    }

    companion object {
        const val FOLDER = "Exportados"

        /** `RELATIVE_PATH` of the exported items, as MediaStore stores it (trailing slash). */
        fun folderOf(kind: MediaKind): String =
            when (kind) {
                MediaKind.IMAGE -> "${Environment.DIRECTORY_PICTURES}/$FOLDER/"
                MediaKind.VIDEO -> "${Environment.DIRECTORY_MOVIES}/$FOLDER/"
            }

        fun collectionOf(kind: MediaKind): Uri =
            when (kind) {
                MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
    }
}
