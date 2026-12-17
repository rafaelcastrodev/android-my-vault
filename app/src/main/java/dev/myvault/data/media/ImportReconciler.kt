package dev.myvault.data.media

import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.repository.ImportOperationNotFoundException
import dev.myvault.domain.repository.ImportOperationRepository
import dev.myvault.domain.repository.InvalidImportTransitionException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Reconciles unfinished import operations at every unlock (ADR 0011, D4),
 * skipping the operation of the import in progress:
 *
 * - `SELECTED`, `COPYING`, `ENCRYPTING`, `VERIFYING` (before the item row
 *   exists) → `FAILED` with `INTERRUPTED`. Their files are temporaries or
 *   unreferenced objects, which orphan maintenance removes (ADR 0010, D3).
 * - `READY_TO_DELETE_ORIGINAL` → `ORIGINAL_REMAINS`: the vault copy is
 *   persisted; the original is never deleted automatically (spec 8).
 * - `ORIGINAL_DELETE_REQUESTED` is left for M7.
 *
 * Then clears source URIs left on terminal rows. Pages by id, so rows that
 * leave the unfinished set do not shift the cursor. Nothing is logged.
 */
class ImportReconciler(
    private val operations: ImportOperationRepository,
) {
    data class Report(
        val failed: Int,
        val originalRemains: Int,
        val sourceUrisCleared: Int,
    )

    suspend fun reconcile(activeOperationId: String?): Report {
        var failed = 0
        var remains = 0
        var after = ""
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = operations.listUnfinished(after, BATCH_SIZE)
            for (operation in page) {
                if (operation.id == activeOperationId) continue
                val target =
                    when (operation.status) {
                        ImportStatus.SELECTED,
                        ImportStatus.COPYING,
                        ImportStatus.ENCRYPTING,
                        ImportStatus.VERIFYING,
                        -> ImportStatus.FAILED

                        ImportStatus.READY_TO_DELETE_ORIGINAL -> ImportStatus.ORIGINAL_REMAINS

                        else -> null
                    } ?: continue
                val moved =
                    try {
                        val code = if (target == ImportStatus.FAILED) ImportErrorCodes.INTERRUPTED else null
                        operations.transition(operation.id, target, errorCode = code)
                        true
                    } catch (_: ImportOperationNotFoundException) {
                        false
                    } catch (_: InvalidImportTransitionException) {
                        false
                    }
                if (moved && target == ImportStatus.FAILED) failed++
                if (moved && target == ImportStatus.ORIGINAL_REMAINS) remains++
            }
            if (page.size < BATCH_SIZE) break
            after = page.last().id
        }
        val cleared = operations.clearTerminalSourceUris()
        return Report(failed, remains, cleared)
    }

    companion object {
        const val BATCH_SIZE = 100
    }
}
