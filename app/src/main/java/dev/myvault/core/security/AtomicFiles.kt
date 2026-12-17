package dev.myvault.core.security

import androidx.annotation.WorkerThread
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Atomic replacement of small private files (ADR 0004 pattern): write a
 * sibling temporary file, `fsync`, validate, then `rename(2)` over the
 * target. A crash leaves either the old or the new content, never a mix.
 */
internal object AtomicFiles {
    fun temporaryFor(target: File): File = File(target.parentFile, target.name + ".tmp")

    @WorkerThread
    fun write(
        target: File,
        bytes: ByteArray,
        validate: (File) -> Unit,
    ) {
        val directory = checkNotNull(target.parentFile)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create key directory")
        val temporary = temporaryFor(target)
        try {
            FileOutputStream(temporary).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            validate(temporary)
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temporary.delete()
        }
        syncDirectory(directory)
    }

    /** Persists the rename; best effort where directories cannot be opened. */
    private fun syncDirectory(directory: File) {
        try {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: IOException) {
            // Not supported on every file system; the rename itself is atomic.
        }
    }
}
