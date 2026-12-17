package dev.myvault.domain.repository

import dev.myvault.domain.model.ImportErrorCode
import dev.myvault.domain.model.ImportOperation
import dev.myvault.domain.model.ImportStatus

interface ImportOperationRepository {
    /** Creates an operation in [ImportStatus.SELECTED]. */
    suspend fun create(sourceUri: String): ImportOperation

    suspend fun get(id: String): ImportOperation?

    /**
     * Moves the operation to [to] in one transaction. Reaching a terminal
     * status clears the source URI in the same transaction.
     *
     * Fails with [ImportOperationNotFoundException] or
     * [InvalidImportTransitionException].
     */
    suspend fun transition(
        id: String,
        to: ImportStatus,
        mediaItemId: String? = null,
        errorCode: ImportErrorCode? = null,
    ): ImportOperation

    /** Operations not in a terminal status, after [afterId] in id order ("" starts from the first). */
    suspend fun listUnfinished(
        afterId: String,
        limit: Int,
    ): List<ImportOperation>

    /** Clears source URIs left on terminal operations. Returns the number cleared. */
    suspend fun clearTerminalSourceUris(): Int
}

class ImportOperationNotFoundException : NoSuchElementException("Import operation not found")

class InvalidImportTransitionException(
    val from: ImportStatus,
    val to: ImportStatus,
) : IllegalStateException("Invalid import transition $from -> $to")
