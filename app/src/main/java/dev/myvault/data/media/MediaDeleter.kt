package dev.myvault.data.media

import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.domain.repository.MediaFiles
import dev.myvault.domain.repository.MediaRepository
import dev.myvault.domain.usecase.DeleteMediaResult
import dev.myvault.domain.usecase.DeleteMediaUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Lets a vault deletion run only while the importer is idle (ADR 0018, D4).
 * The returned hold keeps new imports out until it is closed; `null` when an
 * import is running or its result (possibly an offer to delete the original
 * of a duplicate) is still open.
 */
fun interface ImportIdleGate {
    fun holdIdle(): AutoCloseable?
}

/** What a deletion did (ADR 0018, D5); carries no id or name. */
sealed interface MediaDeletionResult {
    /** [filesPending]: some file could not be removed; orphan maintenance runs at the next unlock. */
    data class Deleted(
        val count: Int,
        val filesPending: Boolean,
    ) : MediaDeletionResult

    /** Refused: the importer is not idle. Nothing changed. */
    data object ImportBusy : MediaDeletionResult

    /** The database transaction failed. Nothing changed. */
    data object Failed : MediaDeletionResult
}

/** [MediaFiles] over the object store; any failure is `false` and no path leaves this class. */
class StoreMediaFiles(
    private val store: VaultObjectStore,
) : MediaFiles {
    override fun deleteContent(objectName: String): Boolean = remove(ObjectKind.CONTENT, objectName)

    override fun deleteThumbnail(thumbnailName: String): Boolean = remove(ObjectKind.THUMBNAIL, thumbnailName)

    private fun remove(
        kind: ObjectKind,
        name: String,
    ): Boolean =
        try {
            store.delete(kind, name)
        } catch (_: Exception) {
            // SecurityException, invalid name: left to orphan maintenance (ADR 0010, D3).
            false
        }
}

/**
 * Deletes vault items (ADR 0018, application-scoped): refuses while the
 * importer is not idle (D4), runs [DeleteMediaUseCase] (rows in one
 * transaction, then files, D1), drops the deleted items' thumbnails from
 * the memory cache and, when a file stayed behind, re-arms orphan
 * maintenance for the next unlock (D5).
 *
 * Once the importer hold is taken, the work runs to its end even if the
 * caller is cancelled (lock, screen closed): the rows committed must have
 * their files unlinked and the follow-ups done. Nothing is logged.
 */
class MediaDeleter(
    private val imports: ImportIdleGate,
    private val files: MediaFiles,
    private val onFilesPending: () -> Unit,
    private val evictThumbnails: (Set<String>) -> Unit,
) {
    /** Deletes [ids] from [media] (the unlocked session's repository). Blocking I/O: call on an I/O dispatcher. */
    suspend fun delete(
        media: MediaRepository,
        ids: Set<String>,
    ): MediaDeletionResult {
        if (ids.isEmpty()) return MediaDeletionResult.Deleted(0, filesPending = false)
        currentCoroutineContext().ensureActive()
        val hold = imports.holdIdle() ?: return MediaDeletionResult.ImportBusy
        return hold.use {
            withContext(NonCancellable) {
                val result =
                    try {
                        DeleteMediaUseCase(media, files)(ids)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Database failure (closed by a lock, I/O error): the transaction rolled back.
                        return@withContext MediaDeletionResult.Failed
                    }
                finish(result)
            }
        }
    }

    private fun finish(result: DeleteMediaResult): MediaDeletionResult {
        if (result.deletedIds.isNotEmpty()) evictThumbnails(result.deletedIds)
        if (result.filesPending) onFilesPending()
        return MediaDeletionResult.Deleted(result.count, result.filesPending)
    }
}
