package dev.myvault.domain.usecase

import dev.myvault.domain.model.ImportErrorCode
import dev.myvault.domain.model.ImportOperation
import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.repository.ImportOperationNotFoundException
import dev.myvault.domain.repository.ImportOperationRepository
import dev.myvault.domain.repository.InvalidImportTransitionException

class StartImportOperationUseCase(
    private val operations: ImportOperationRepository,
) {
    suspend operator fun invoke(sourceUri: String): ImportOperation = operations.create(sourceUri)
}

sealed interface ImportTransitionResult {
    data class Success(
        val operation: ImportOperation,
    ) : ImportTransitionResult

    data object NotFound : ImportTransitionResult

    data class Rejected(
        val from: ImportStatus,
        val to: ImportStatus,
    ) : ImportTransitionResult
}

class AdvanceImportOperationUseCase(
    private val operations: ImportOperationRepository,
) {
    suspend operator fun invoke(
        id: String,
        to: ImportStatus,
        mediaItemId: String? = null,
        errorCode: ImportErrorCode? = null,
    ): ImportTransitionResult =
        try {
            ImportTransitionResult.Success(operations.transition(id, to, mediaItemId, errorCode))
        } catch (_: ImportOperationNotFoundException) {
            ImportTransitionResult.NotFound
        } catch (e: InvalidImportTransitionException) {
            ImportTransitionResult.Rejected(e.from, e.to)
        }
}

/** Sweep that removes source URIs remaining on terminal operations. */
class ClearTerminalSourceUrisUseCase(
    private val operations: ImportOperationRepository,
) {
    suspend operator fun invoke(): Int = operations.clearTerminalSourceUris()
}
