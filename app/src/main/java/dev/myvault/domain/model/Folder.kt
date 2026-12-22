package dev.myvault.domain.model

import java.text.Normalizer
import java.time.Instant
import java.util.Locale

/** A virtual folder. Media items reference it by [id]; deleting it never deletes media. */
data class Folder(
    val id: String,
    val name: FolderName,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/**
 * A validated folder name: NFC-normalized, trimmed, non-empty and at most
 * [MAX_LENGTH] Unicode code points. Uniqueness is case-insensitive and is
 * compared through [key].
 */
@JvmInline
value class FolderName private constructor(
    val value: String,
) {
    /** Case-insensitive comparison key (Unicode lowercase, locale-independent). */
    val key: String get() = value.lowercase(Locale.ROOT)

    override fun toString(): String = "FolderName(<redacted>)"

    companion object {
        const val MAX_LENGTH = 64

        fun parse(raw: String): FolderNameResult {
            val normalized = Normalizer.normalize(raw, Normalizer.Form.NFC).trim()
            return when {
                normalized.isEmpty() -> {
                    FolderNameResult.Invalid(FolderNameError.EMPTY)
                }

                normalized.codePointCount(0, normalized.length) > MAX_LENGTH -> {
                    FolderNameResult.Invalid(FolderNameError.TOO_LONG)
                }

                else -> {
                    FolderNameResult.Valid(FolderName(normalized))
                }
            }
        }

        /** Restores a name already validated before persistence. */
        fun fromTrusted(value: String): FolderName = FolderName(value)
    }
}

sealed interface FolderNameResult {
    data class Valid(
        val name: FolderName,
    ) : FolderNameResult

    data class Invalid(
        val error: FolderNameError,
    ) : FolderNameResult
}

enum class FolderNameError { EMPTY, TOO_LONG }

/** Keyset cursor for folder listing ordered by name key. */
data class FolderCursor(
    val nameKey: String,
)

data class FolderPage(
    val items: List<Folder>,
    val next: FolderCursor?,
)

/**
 * A folder with the number of media items that reference it (ADR 0017, D2),
 * counted when the page was read. [toString] leaves the name out.
 */
data class FolderSummary(
    val folder: Folder,
    val itemCount: Int,
) {
    val id: String get() = folder.id
    val cursor: FolderCursor get() = FolderCursor(folder.name.key)

    override fun toString(): String = "FolderSummary(count=$itemCount)"
}

data class FolderSummaryPage(
    val items: List<FolderSummary>,
    val next: FolderCursor?,
)
