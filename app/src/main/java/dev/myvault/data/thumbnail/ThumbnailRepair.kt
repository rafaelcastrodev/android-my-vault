package dev.myvault.data.thumbnail

import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.StorageException
import dev.myvault.core.storage.StoredObject
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.domain.repository.MediaRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Collections

/** Rebuilds a missing or broken thumbnail (ADR 0013, D6). */
fun interface ThumbnailRepairer {
    /**
     * @param failedName the thumbnail name that failed to load, or `null` if the item had none.
     * @return a thumbnail name to load now, or `null` when none can be produced (or the vault locked).
     */
    suspend fun repair(
        itemId: String,
        failedName: String?,
    ): String?
}

/**
 * ADR 0013, D6: on-demand regeneration from the encrypted content object.
 *
 * - One at a time ([mutex]), which also makes it one per item: a caller that
 *   waited finds the row already pointing at the new thumbnail and gets it.
 * - Items that cannot get a thumbnail (content missing or corrupted, no
 *   decodable frame, result too large) are remembered until the process
 *   ends, so a broken item is not retried on every scroll. Transient storage
 *   errors, locks and cancellations are not remembered.
 * - Order: render in memory → store under a new name, validated (ADR 0010)
 *   → swap `thumbnailName` only if the row still holds the old value → delete
 *   the old file. If the row is gone or changed, the new object is deleted.
 *
 * Nothing is logged; no decrypted file is written ([ThumbnailRenderer]).
 */
class ThumbnailRepair<H : AutoCloseable>(
    private val session: VaultSession<H>,
    private val mediaOf: (H) -> MediaRepository,
    private val store: VaultObjectStore,
    private val renderer: ThumbnailRenderer,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxThumbnailBytes: Int = ThumbnailLoader.MAX_THUMBNAIL_BYTES,
) : ThumbnailRepairer {
    private val mutex = Mutex()
    private val failed: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** Item ids whose regeneration failed in this process. */
    fun hasFailed(itemId: String): Boolean = itemId in failed

    override suspend fun repair(
        itemId: String,
        failedName: String?,
    ): String? {
        if (itemId in failed) return null
        return mutex.withLock {
            if (itemId in failed) return@withLock null
            withContext(dispatcher) { repairLocked(itemId, failedName) }
        }
    }

    private suspend fun repairLocked(
        itemId: String,
        failedName: String?,
    ): String? {
        val generation = session.currentGeneration()
        val handle = session.databaseOrNull() ?: return null
        val cipher = session.withKeys { it.objectCipher } ?: return null
        val media = mediaOf(handle)
        val item = media.get(itemId) ?: return remember(itemId)
        val current = item.thumbnailName
        // Already replaced (by a repair this caller waited for), or the caller held a stale name.
        if (current != null && current != failedName) return current

        val bytes =
            try {
                store
                    .openSeekableChannel(
                        ObjectKind.CONTENT,
                        item.objectName,
                        cipher,
                    ).use { renderer.render(it, item.kind) }
            } catch (_: StorageException.ObjectMissing) {
                null
            } catch (_: VaultCryptoException) {
                null
            } ?: return remember(itemId)
        if (bytes.size > maxThumbnailBytes) {
            bytes.fill(0)
            return remember(itemId)
        }

        var stored: StoredObject? = null
        var swapAttempted = false
        store.reserve(ObjectKind.THUMBNAIL).use { reservation ->
            try {
                stored =
                    try {
                        store.write(reservation, cipher, bytes.size.toLong()) { it.write(bytes) }
                    } finally {
                        bytes.fill(0)
                    }
                val created = checkNotNull(stored)
                if (session.currentGeneration() != generation) return null
                swapAttempted = true
                val swapped = withContext(NonCancellable) { media.replaceThumbnail(itemId, current, created.name) }
                if (!swapped) {
                    store.delete(ObjectKind.THUMBNAIL, created.name)
                    return media.get(itemId)?.thumbnailName
                }
                if (current != null) store.delete(ObjectKind.THUMBNAIL, current)
                return created.name
            } finally {
                // Not referenced by any row: nothing would ever load it. After a swap attempt that
                // threw, the row may point at it; orphan maintenance decides (ADR 0010, D3).
                val created = stored
                if (created != null && !swapAttempted) {
                    withContext(NonCancellable) { store.delete(ObjectKind.THUMBNAIL, created.name) }
                }
            }
        }
    }

    private fun remember(itemId: String): String? {
        failed += itemId
        return null
    }
}
