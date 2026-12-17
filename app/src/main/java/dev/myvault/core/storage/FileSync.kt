package dev.myvault.core.storage

import androidx.annotation.WorkerThread
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** Durability helpers for the vault directories. */
object FileSync {
    /**
     * `fsync` of [directory], persisting a rename inside it. Best effort: the
     * rename itself is atomic; this only makes it survive a power loss.
     *
     * @return `false` if the directory could not be synced.
     */
    @WorkerThread
    fun syncDirectory(directory: File): Boolean =
        try {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
            true
        } catch (_: IOException) {
            false
        }
}
