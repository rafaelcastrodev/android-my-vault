package dev.myvault.core.storage

import android.content.Context
import androidx.annotation.WorkerThread
import dev.myvault.core.crypto.ObjectKind
import java.io.File

/**
 * Physical layout of the vault (ADR 0004, ADR 0010): flat directories under
 * [root] (`noBackupFilesDir/vault` in production) for content objects,
 * thumbnails and write temporaries. Every file is named by its physical
 * object name (32 lower-case hex characters, no extension), which carries
 * no information about the original media.
 */
class VaultStorageLayout(
    val root: File,
) {
    val objectsDirectory: File = File(root, OBJECTS)
    val thumbnailsDirectory: File = File(root, THUMBNAILS)
    val temporaryDirectory: File = File(root, TEMPORARY)

    fun directoryFor(kind: ObjectKind): File =
        when (kind) {
            ObjectKind.CONTENT -> objectsDirectory
            ObjectKind.THUMBNAIL -> thumbnailsDirectory
        }

    /** Final location of an object. @throws IllegalArgumentException for an invalid name. */
    fun objectFile(
        kind: ObjectKind,
        name: String,
    ): File = File(directoryFor(kind), requireValidName(name))

    /** Write temporary of an object; content and thumbnail names never collide (128 random bits). */
    fun temporaryFile(name: String): File = File(temporaryDirectory, requireValidName(name))

    /** Creates the three directories. @throws StorageException.Io if one cannot be created. */
    @WorkerThread
    fun ensureDirectories() {
        for (directory in listOf(objectsDirectory, thumbnailsDirectory, temporaryDirectory)) {
            if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
                throw StorageException.Io()
            }
        }
    }

    companion object {
        const val OBJECTS = "objects"
        const val THUMBNAILS = "thumbs"
        const val TEMPORARY = "tmp"

        fun default(context: Context): VaultStorageLayout = VaultStorageLayout(File(context.noBackupFilesDir, "vault"))

        fun isValidName(name: String): Boolean = ObjectNameGenerator.NAME_PATTERN.matches(name)

        fun requireValidName(name: String): String {
            require(isValidName(name)) { "Invalid object name" }
            return name
        }
    }
}
