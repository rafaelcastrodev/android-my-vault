package dev.myvault.data.media

import androidx.room3.withWriteTransaction
import dev.myvault.core.database.VaultDatabase
import dev.myvault.data.common.IdGenerator
import dev.myvault.domain.model.ImportErrorCode
import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.repository.ImportOperationRepository
import java.time.Clock

/** Outcome of [ImportCatalog.commit]. */
sealed interface CommitResult {
    /** The new row was inserted under the reserved names. */
    data class Added(
        val item: MediaItem,
    ) : CommitResult

    /** An item with the same content SHA-256 exists; nothing was inserted (ADR 0011, D5). */
    data class Duplicate(
        val existing: MediaItem,
    ) : CommitResult
}

/** Metadata operations of one import (ADR 0011). */
interface ImportCatalog {
    val operations: ImportOperationRepository

    suspend fun findByContentSha256(sha256: ByteArray): MediaItem?

    /**
     * In one transaction: inserts [item] (or finds the existing item with the
     * same SHA-256) and moves the operation to `READY_TO_DELETE_ORIGINAL`
     * linked to it (spec 8, step 10).
     */
    suspend fun commit(
        operationId: String,
        item: NewMediaItem,
    ): CommitResult
}

class RoomImportCatalog(
    private val database: VaultDatabase,
    clock: Clock = Clock.systemUTC(),
    ids: IdGenerator = IdGenerator.RandomUuid,
) : ImportCatalog {
    private val media = RoomMediaRepository(database, clock, ids)
    override val operations: ImportOperationRepository = RoomImportOperationRepository(database, clock, ids)

    override suspend fun findByContentSha256(sha256: ByteArray): MediaItem? = media.findByContentSha256(sha256)

    override suspend fun commit(
        operationId: String,
        item: NewMediaItem,
    ): CommitResult {
        val sha256 = requireNotNull(item.contentSha256) { "An imported item needs its content SHA-256" }
        return database.withWriteTransaction {
            val existing = media.findByContentSha256(sha256)
            val result = if (existing != null) CommitResult.Duplicate(existing) else CommitResult.Added(media.add(item))
            val linked =
                when (result) {
                    is CommitResult.Added -> result.item.id
                    is CommitResult.Duplicate -> result.existing.id
                }
            operations.transition(operationId, ImportStatus.READY_TO_DELETE_ORIGINAL, mediaItemId = linked)
            result
        }
    }
}

/** Error codes persisted in `import_operations.errorCode` by the importer and the reconciler (ADRs 0011, 0012). */
object ImportErrorCodes {
    val SOURCE_UNREADABLE = ImportErrorCode("SOURCE_UNREADABLE")
    val UNSUPPORTED_TYPE = ImportErrorCode("UNSUPPORTED_TYPE")
    val STORAGE_FULL = ImportErrorCode("STORAGE_FULL")
    val VALIDATION_FAILED = ImportErrorCode("VALIDATION_FAILED")
    val STORAGE_ERROR = ImportErrorCode("STORAGE_ERROR")
    val INTERNAL_ERROR = ImportErrorCode("INTERNAL_ERROR")
    val CANCELLED = ImportErrorCode("CANCELLED")
    val INTERRUPTED = ImportErrorCode("INTERRUPTED")

    // M7: why the original remains (ORIGINAL_REMAINS) after the item was registered.
    val ORIGINAL_KEPT = ImportErrorCode("ORIGINAL_KEPT")
    val DELETE_UNSUPPORTED = ImportErrorCode("DELETE_UNSUPPORTED")
    val DELETE_DECLINED = ImportErrorCode("DELETE_DECLINED")
    val DELETE_FAILED = ImportErrorCode("DELETE_FAILED")
    val DELETE_UNVERIFIED = ImportErrorCode("DELETE_UNVERIFIED")
    val SOURCE_GONE = ImportErrorCode("SOURCE_GONE")
}
