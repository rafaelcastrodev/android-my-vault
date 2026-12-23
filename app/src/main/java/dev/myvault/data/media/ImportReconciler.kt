package dev.myvault.data.media

import dev.myvault.domain.model.ImportErrorCode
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
 *   persisted; the original is never deleted automatically (spec 8), and an
 *   offer made before a lock is dropped (ADR 0012, D5).
 * - `ORIGINAL_DELETE_REQUESTED` → the check of ADR 0012, D4 with the stored
 *   source URI: `FileNotFoundException` → `COMPLETED`; still opens →
 *   `ORIGINAL_REMAINS` with `DELETE_FAILED` (the request did not delete it;
 *   the dialog's answer was never seen); anything else, or no URI →
 *   `ORIGINAL_REMAINS` with `DELETE_UNVERIFIED`. Picker grants do not
 *   survive the process, so after a restart this is usually unverified.
 *
 * Then clears source URIs left on terminal rows. Pages by id, so rows that
 * leave the unfinished set do not shift the cursor. Nothing is logged.
 *
 * @param probe opens a source without reading it (blocking; run off the main thread).
 */
class ImportReconciler(
    private val operations: ImportOperationRepository,
    private val probe: (String) -> SourcePresence,
) {
    data class Report(
        val failed: Int,
        val originalRemains: Int,
        val sourceUrisCleared: Int,
        val completed: Int = 0,
    )

    /** @param activeOperationIds operations of this session's batch or open offer, left alone. */
    suspend fun reconcile(activeOperationIds: Set<String>): Report {
        var failed = 0
        var remains = 0
        var completed = 0
        var after = ""
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = operations.listUnfinished(after, BATCH_SIZE)
            for (operation in page) {
                if (operation.id in activeOperationIds) continue
                val (target, code) =
                    when (operation.status) {
                        ImportStatus.SELECTED,
                        ImportStatus.COPYING,
                        ImportStatus.ENCRYPTING,
                        ImportStatus.VERIFYING,
                        -> ImportStatus.FAILED to ImportErrorCodes.INTERRUPTED

                        ImportStatus.READY_TO_DELETE_ORIGINAL -> ImportStatus.ORIGINAL_REMAINS to null

                        ImportStatus.ORIGINAL_DELETE_REQUESTED -> checkRequestedDeletion(operation.sourceUri)

                        else -> continue
                    }
                val moved =
                    try {
                        operations.transition(operation.id, target, errorCode = code)
                        true
                    } catch (_: ImportOperationNotFoundException) {
                        false
                    } catch (_: InvalidImportTransitionException) {
                        false
                    }
                if (moved && target == ImportStatus.FAILED) failed++
                if (moved && target == ImportStatus.ORIGINAL_REMAINS) remains++
                if (moved && target == ImportStatus.COMPLETED) completed++
            }
            if (page.size < BATCH_SIZE) break
            after = page.last().id
        }
        val cleared = operations.clearTerminalSourceUris()
        return Report(failed, remains, cleared, completed)
    }

    private fun checkRequestedDeletion(sourceUri: String?): Pair<ImportStatus, ImportErrorCode?> =
        when (sourceUri?.let(probe) ?: SourcePresence.UNKNOWN) {
            SourcePresence.GONE -> ImportStatus.COMPLETED to null
            SourcePresence.PRESENT -> ImportStatus.ORIGINAL_REMAINS to ImportErrorCodes.DELETE_FAILED
            SourcePresence.UNKNOWN -> ImportStatus.ORIGINAL_REMAINS to ImportErrorCodes.DELETE_UNVERIFIED
        }

    companion object {
        const val BATCH_SIZE = 100
    }
}
