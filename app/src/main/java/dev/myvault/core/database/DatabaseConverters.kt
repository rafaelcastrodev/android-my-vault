package dev.myvault.core.database

import androidx.room3.ColumnTypeConverter
import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaStatus
import java.time.Instant

/**
 * Column converters. Enums are stored as explicit, stable codes so that
 * renaming a Kotlin constant cannot silently change persisted values.
 */
object DatabaseConverters {
    @ColumnTypeConverter
    fun instantToMillis(value: Instant?): Long? = value?.toEpochMilli()

    @ColumnTypeConverter
    fun millisToInstant(value: Long?): Instant? = value?.let(Instant::ofEpochMilli)

    @ColumnTypeConverter
    fun mediaKindToCode(value: MediaKind): String =
        when (value) {
            MediaKind.IMAGE -> "IMAGE"
            MediaKind.VIDEO -> "VIDEO"
        }

    @ColumnTypeConverter
    fun codeToMediaKind(value: String): MediaKind =
        when (value) {
            "IMAGE" -> MediaKind.IMAGE
            "VIDEO" -> MediaKind.VIDEO
            else -> error("Unknown media kind code")
        }

    @ColumnTypeConverter
    fun mediaStatusToCode(value: MediaStatus): String =
        when (value) {
            MediaStatus.READY -> "READY"
            MediaStatus.ERROR -> "ERROR"
        }

    @ColumnTypeConverter
    fun codeToMediaStatus(value: String): MediaStatus =
        when (value) {
            "READY" -> MediaStatus.READY
            "ERROR" -> MediaStatus.ERROR
            else -> error("Unknown media status code")
        }

    @ColumnTypeConverter
    fun importStatusToCode(value: ImportStatus): String = IMPORT_STATUS_CODES.getValue(value)

    @ColumnTypeConverter
    fun codeToImportStatus(value: String): ImportStatus =
        IMPORT_STATUS_BY_CODE[value] ?: error("Unknown import status code")

    /** Persisted codes; also used verbatim in DAO SQL. Never change existing entries. */
    val IMPORT_STATUS_CODES: Map<ImportStatus, String> =
        mapOf(
            ImportStatus.SELECTED to "SELECTED",
            ImportStatus.COPYING to "COPYING",
            ImportStatus.ENCRYPTING to "ENCRYPTING",
            ImportStatus.VERIFYING to "VERIFYING",
            ImportStatus.READY_TO_DELETE_ORIGINAL to "READY_TO_DELETE_ORIGINAL",
            ImportStatus.ORIGINAL_DELETE_REQUESTED to "ORIGINAL_DELETE_REQUESTED",
            ImportStatus.COMPLETED to "COMPLETED",
            ImportStatus.ORIGINAL_REMAINS to "ORIGINAL_REMAINS",
            ImportStatus.FAILED to "FAILED",
        )

    private val IMPORT_STATUS_BY_CODE = IMPORT_STATUS_CODES.entries.associate { (k, v) -> v to k }
}
