package dev.myvault.core.storage

import android.content.Context
import android.os.storage.StorageManager
import androidx.annotation.WorkerThread
import java.io.File
import java.io.IOException
import java.util.UUID

/** Free-space queries for the volume that holds the vault. All calls block. */
interface SpaceProbe {
    /** Bytes free for this app right now, without clearing anything. */
    @WorkerThread
    @Throws(IOException::class)
    fun freeBytes(): Long

    /** Bytes the system could make available, counting cache files of other apps it may clear. */
    @WorkerThread
    @Throws(IOException::class)
    fun allocatableBytes(): Long

    /** Asks the system to clear cache until [bytes] are free. @throws IOException if it cannot. */
    @WorkerThread
    @Throws(IOException::class)
    fun allocate(bytes: Long)
}

/**
 * Free-space policy before a write (ADR 0010, D2): the estimated ciphertext
 * plus a fixed reserve of [reserveBytes] must be allocatable. When it only
 * fits by counting other apps' cache, the system is asked to clear it first.
 * An unknown size checks only the reserve; ENOSPC during the write is still
 * reported as [StorageException.StorageFull].
 */
class SpacePolicy(
    private val probe: SpaceProbe,
    val reserveBytes: Long = DEFAULT_RESERVE_BYTES,
) {
    /**
     * @param estimatedBytes upper bound of the bytes the write will add, or `null` if unknown.
     * @throws StorageException.StorageFull if the space is not available.
     * @throws StorageException.Io if the volume cannot be queried.
     */
    @WorkerThread
    fun ensureSpace(estimatedBytes: Long?) {
        require(estimatedBytes == null || estimatedBytes >= 0) { "estimatedBytes must not be negative" }
        val required = saturatingAdd(estimatedBytes ?: 0L, reserveBytes)
        val fits =
            try {
                if (probe.freeBytes() >= required) return
                probe.allocatableBytes() >= required
            } catch (_: IOException) {
                throw StorageException.Io()
            }
        if (!fits) throw StorageException.StorageFull()
        try {
            probe.allocate(required)
        } catch (_: IOException) {
            // The cache could not be cleared after all.
            throw StorageException.StorageFull()
        }
    }

    private fun saturatingAdd(
        a: Long,
        b: Long,
    ): Long = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

    companion object {
        const val DEFAULT_RESERVE_BYTES: Long = 64L * 1024 * 1024
    }
}

/**
 * [SpaceProbe] over [StorageManager] for the volume of [path]
 * (`getUuidForPath`). No permission is needed: `allocateBytes` only clears
 * cache files the system manages.
 */
class StorageManagerSpaceProbe(
    context: Context,
    private val path: File,
) : SpaceProbe {
    private val storageManager = context.getSystemService(StorageManager::class.java)

    @Volatile
    private var uuid: UUID? = null

    override fun freeBytes(): Long = existingAncestor().usableSpace

    override fun allocatableBytes(): Long = storageManager.getAllocatableBytes(volume())

    override fun allocate(bytes: Long) {
        storageManager.allocateBytes(volume(), bytes)
    }

    private fun volume(): UUID = uuid ?: storageManager.getUuidForPath(existingAncestor()).also { uuid = it }

    /** The vault directory may not exist yet; its volume is the one of its nearest existing parent. */
    private fun existingAncestor(): File {
        var current: File? = path
        while (current != null && !current.exists()) current = current.parentFile
        return current ?: throw IOException("No existing directory")
    }
}
