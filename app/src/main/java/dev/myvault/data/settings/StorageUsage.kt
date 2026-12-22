package dev.myvault.data.settings

import androidx.annotation.WorkerThread
import dev.myvault.domain.model.MediaKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/** What the settings screen shows about storage (spec RF-11, ADR 0019): numbers only, no path. */
data class StorageSummary(
    val photos: Int,
    val videos: Int,
    /** Every file under the vault directory: objects, thumbnails, temporaries, keys and the database. */
    val vaultBytes: Long,
    /** Space available to the app on the volume that holds the vault. */
    val freeBytes: Long,
)

fun interface StorageSummarySource {
    /** `null` when locked or when anything fails (the screen shows a generic message). */
    suspend fun summary(): StorageSummary?
}

/**
 * Computes [StorageSummary] on [dispatcher] (ADR 0019): counts from the
 * unlocked database ([counts] returns `null` when locked) and sizes from the
 * vault directory [root]. Nothing is cached or logged.
 */
class VaultStorageUsage(
    private val counts: suspend () -> Map<MediaKind, Int>?,
    private val root: File,
    private val freeSpace: (File) -> Long = File::getUsableSpace,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : StorageSummarySource {
    override suspend fun summary(): StorageSummary? =
        withContext(dispatcher) {
            try {
                val byKind = counts() ?: return@withContext null
                StorageSummary(
                    photos = byKind[MediaKind.IMAGE] ?: 0,
                    videos = byKind[MediaKind.VIDEO] ?: 0,
                    vaultBytes = directorySize(root),
                    freeBytes = freeSpace(root).coerceAtLeast(0),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    companion object {
        /** Sum of regular file sizes under [directory]; symbolic links are not followed. */
        @WorkerThread
        fun directorySize(directory: File): Long =
            directory
                .walkTopDown()
                .onEnter {
                    !java.nio.file.Files
                        .isSymbolicLink(it.toPath())
                }.filter {
                    java.nio.file.Files
                        .isRegularFile(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                }.sumOf { it.length() }
    }
}
