package dev.myvault.domain.model

import java.time.Instant

enum class ImportStatus(
    val isTerminal: Boolean,
) {
    SELECTED(false),
    COPYING(false),
    ENCRYPTING(false),
    VERIFYING(false),
    READY_TO_DELETE_ORIGINAL(false),
    ORIGINAL_DELETE_REQUESTED(false),
    COMPLETED(true),
    ORIGINAL_REMAINS(true),
    FAILED(true),
}

/**
 * Recoverable state of one import. [sourceUri] is kept only while the
 * operation is active and is cleared when it reaches a terminal status.
 */
data class ImportOperation(
    val id: String,
    val sourceUri: String?,
    val mediaItemId: String?,
    val status: ImportStatus,
    val createdAt: Instant,
    val updatedAt: Instant,
    val errorCode: ImportErrorCode?,
)

/**
 * Internal error code: an upper-case token, so it can never carry a path,
 * URI or other private content.
 */
@JvmInline
value class ImportErrorCode(
    val value: String,
) {
    init {
        require(PATTERN.matches(value)) { "Invalid import error code" }
    }

    private companion object {
        val PATTERN = Regex("[A-Z][A-Z0-9_]{0,47}")
    }
}
