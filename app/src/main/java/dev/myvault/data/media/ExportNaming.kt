package dev.myvault.data.media

import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * File name of an exported item (ADR 0021, E6): `IMG_`/`VID_`, date and time
 * and the extension of the MIME type. The date is the original one or, when
 * unknown, the date of the export, never the import date: that would reveal
 * when the item entered the vault.
 *
 * @param platformExtension extension for types [MimeSniffer] does not detect (`MimeTypeMap` in the app).
 */
class ExportNaming(
    private val platformExtension: (String) -> String?,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    /**
     * @param attempt 0 for the plain name; MediaStore numbers up to 31
     *   duplicates of a name, and a later attempt starts a new series (`_2`, `_3`, …).
     * @return `null` when the type has no known extension.
     */
    fun displayName(
        item: MediaItem,
        exportedAt: Instant,
        attempt: Int = 0,
    ): String? {
        val extension = extensionOf(item.mimeType) ?: return null
        val prefix = if (item.kind == MediaKind.VIDEO) "VID" else "IMG"
        val date = FORMAT.format((item.originalDate ?: exportedAt).atZone(zone()))
        val series = if (attempt == 0) "" else "_${attempt + 1}"
        return "${prefix}_$date$series.$extension"
    }

    private fun extensionOf(mimeType: String): String? =
        EXTENSIONS[mimeType] ?: platformExtension(mimeType)?.takeIf { it.isNotBlank() }

    private companion object {
        val FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT)

        /** Every type [MimeSniffer] detects. */
        val EXTENSIONS =
            mapOf(
                "image/jpeg" to "jpg",
                "image/png" to "png",
                "image/gif" to "gif",
                "image/webp" to "webp",
                "image/avif" to "avif",
                "image/heic" to "heic",
                "image/heic-sequence" to "heics",
                "image/heif" to "heif",
                "video/mp4" to "mp4",
                "video/quicktime" to "mov",
                "video/3gpp" to "3gp",
                "video/3gpp2" to "3g2",
                "video/webm" to "webm",
                "video/x-matroska" to "mkv",
            )
    }
}
