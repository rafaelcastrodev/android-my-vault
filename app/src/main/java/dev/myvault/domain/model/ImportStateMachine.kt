package dev.myvault.domain.model

import dev.myvault.domain.model.ImportStatus.COMPLETED
import dev.myvault.domain.model.ImportStatus.COPYING
import dev.myvault.domain.model.ImportStatus.ENCRYPTING
import dev.myvault.domain.model.ImportStatus.FAILED
import dev.myvault.domain.model.ImportStatus.ORIGINAL_DELETE_REQUESTED
import dev.myvault.domain.model.ImportStatus.ORIGINAL_REMAINS
import dev.myvault.domain.model.ImportStatus.READY_TO_DELETE_ORIGINAL
import dev.myvault.domain.model.ImportStatus.SELECTED
import dev.myvault.domain.model.ImportStatus.VERIFYING

/**
 * Allowed [ImportStatus] transitions (spec section 8).
 *
 * - Before validation completes, any failure ends in [FAILED]; the original
 *   is untouched.
 * - From [READY_TO_DELETE_ORIGINAL] on, the Vault copy is valid and
 *   persisted, so a failure or a cancelled deletion ends in
 *   [ORIGINAL_REMAINS], never [FAILED].
 * - Terminal states have no outgoing transitions.
 */
object ImportStateMachine {
    private val transitions: Map<ImportStatus, Set<ImportStatus>> =
        mapOf(
            SELECTED to setOf(COPYING, FAILED),
            COPYING to setOf(ENCRYPTING, FAILED),
            ENCRYPTING to setOf(VERIFYING, FAILED),
            VERIFYING to setOf(READY_TO_DELETE_ORIGINAL, FAILED),
            READY_TO_DELETE_ORIGINAL to setOf(ORIGINAL_DELETE_REQUESTED, ORIGINAL_REMAINS),
            ORIGINAL_DELETE_REQUESTED to setOf(COMPLETED, ORIGINAL_REMAINS),
            COMPLETED to emptySet(),
            ORIGINAL_REMAINS to emptySet(),
            FAILED to emptySet(),
        )

    fun canTransition(
        from: ImportStatus,
        to: ImportStatus,
    ): Boolean = to in transitions.getValue(from)

    fun allowedFrom(from: ImportStatus): Set<ImportStatus> = transitions.getValue(from)

    /** States after which the operation must reference its persisted media item. */
    fun requiresMediaItem(status: ImportStatus): Boolean =
        status == READY_TO_DELETE_ORIGINAL ||
            status == ORIGINAL_DELETE_REQUESTED ||
            status == COMPLETED
}
