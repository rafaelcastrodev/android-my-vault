package dev.myvault.data.media

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.WorkerThread
import androidx.core.net.toUri
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.time.Instant

/**
 * Non-identifying metadata of a source (ADR 0011): never a name, path or
 * other column that identifies the file. Every field is optional; the
 * provider may not report it.
 */
data class SourceMetadata(
    val sizeBytes: Long? = null,
    val mimeType: String? = null,
    val dateTaken: Instant? = null,
    val durationMs: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
)

/** The source could not be opened or read (expired grant, provider error, I/O). Fixed message, no cause. */
class SourceUnavailableException : IOException("Media source unavailable")

/** Where imported bytes come from. Blocking calls; never on the main thread. */
interface MediaSource {
    /** Best effort: a provider that reports nothing yields an empty [SourceMetadata]. */
    @WorkerThread
    fun metadata(uri: String): SourceMetadata

    /** @throws SourceUnavailableException if the source cannot be opened. */
    @WorkerThread
    fun open(uri: String): InputStream

    /** Opens and closes the source without reading it (ADR 0012, D4). */
    @WorkerThread
    fun probe(uri: String): SourcePresence
}

/**
 * [MediaSource] over [ContentResolver] for Photo Picker URIs (and any other
 * `content:`/`file:` URI). The query asks only for the columns in
 * [PROJECTION]; when the provider rejects them, only the size is asked; the
 * MIME type falls back to [ContentResolver.getType]. It is a hint: the
 * importer identifies the real type from the bytes (D7).
 */
class ContentMediaSource(
    private val resolver: ContentResolver,
) : MediaSource {
    override fun metadata(uri: String): SourceMetadata {
        val parsed = uri.toUri()
        val queried =
            query(parsed, PROJECTION) { cursor ->
                SourceMetadata(
                    sizeBytes = cursor.positiveLong(MediaStore.MediaColumns.SIZE),
                    mimeType = cursor.string(MediaStore.MediaColumns.MIME_TYPE),
                    dateTaken =
                        cursor
                            .positiveLong(
                                MediaStore.MediaColumns.DATE_TAKEN,
                            )?.let(Instant::ofEpochMilli),
                    durationMs = cursor.positiveLong(MediaStore.MediaColumns.DURATION),
                    width = cursor.positiveLong(MediaStore.MediaColumns.WIDTH)?.toInt(),
                    height = cursor.positiveLong(MediaStore.MediaColumns.HEIGHT)?.toInt(),
                )
            }
                ?: query(
                    parsed,
                    SIZE_ONLY,
                ) { cursor -> SourceMetadata(sizeBytes = cursor.positiveLong(OpenableColumns.SIZE)) }
                ?: SourceMetadata()
        val mimeType = queried.mimeType ?: safeType(parsed)
        return queried.copy(mimeType = mimeType)
    }

    override fun open(uri: String): InputStream =
        try {
            resolver.openInputStream(uri.toUri())
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        } ?: throw SourceUnavailableException()

    override fun probe(uri: String): SourcePresence =
        try {
            val stream = resolver.openInputStream(uri.toUri())
            if (stream == null) {
                SourcePresence.UNKNOWN
            } else {
                try {
                    stream.close()
                } catch (_: IOException) {
                    // Opened: the source exists.
                }
                SourcePresence.PRESENT
            }
        } catch (_: FileNotFoundException) {
            SourcePresence.GONE
        } catch (_: IOException) {
            SourcePresence.UNKNOWN
        } catch (_: RuntimeException) {
            // SecurityException (grant gone), IllegalArgumentException, IllegalStateException, ...
            SourcePresence.UNKNOWN
        }

    private fun <T> query(
        uri: Uri,
        projection: Array<String>,
        read: (Cursor) -> T,
    ): T? =
        try {
            resolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) read(cursor) else null
            }
        } catch (_: IllegalArgumentException) {
            // Unknown column for this provider.
            null
        } catch (_: SecurityException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: IllegalStateException) {
            null
        }

    private fun safeType(uri: Uri): String? =
        try {
            resolver.getType(uri)
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun Cursor.positiveLong(column: String): Long? {
        val index = getColumnIndex(column)
        if (index < 0 || isNull(index)) return null
        return try {
            getLong(index).takeIf { it > 0 }
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun Cursor.string(column: String): String? {
        val index = getColumnIndex(column)
        if (index < 0 || isNull(index)) return null
        return try {
            getString(index)?.takeIf { it.isNotBlank() }
        } catch (_: RuntimeException) {
            null
        }
    }

    companion object {
        /**
         * Non-identifying columns only: no display name, no data path, no owner or location.
         * The names are those of `MediaStore.PickerMediaColumns` (same strings), declared through
         * `MediaColumns` because the picker constants require an SDK extension level.
         */
        val PROJECTION: Array<String> =
            arrayOf(
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_TAKEN,
                MediaStore.MediaColumns.DURATION,
                MediaStore.MediaColumns.WIDTH,
                MediaStore.MediaColumns.HEIGHT,
            )

        private val SIZE_ONLY = arrayOf(OpenableColumns.SIZE)
    }
}
