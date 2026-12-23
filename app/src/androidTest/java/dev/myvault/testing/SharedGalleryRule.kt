package dev.myvault.testing

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.data.media.MediaStoreSharedGallery
import dev.myvault.domain.model.MediaKind
import org.junit.rules.ExternalResource
import java.security.MessageDigest

/**
 * The app's own items in the export folders of the real MediaStore. The rows
 * found before the test are left alone; every other one is deleted after it.
 */
class SharedGalleryRule : ExternalResource() {
    class Row(
        val uri: Uri,
        val name: String,
        val mimeType: String,
        val folder: String,
        val pending: Boolean,
    )

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver: ContentResolver get() = context.contentResolver
    private var existing: Set<Uri> = emptySet()

    override fun before() {
        existing = query(MediaStore.MATCH_INCLUDE).map { it.uri }.toSet()
    }

    override fun after() {
        rows().forEach { resolver.delete(it.uri, null, null) }
        check(rows().isEmpty()) { "test items left in MediaStore" }
    }

    /** Every item created since the test started, pending ones included. */
    fun rows(): List<Row> = query(MediaStore.MATCH_INCLUDE).filterNot { it.uri in existing }

    fun pending(): List<Row> = rows().filter { it.pending }

    /** What a plain query returns: no pending item. */
    fun visible(): List<Row> = query(MediaStore.MATCH_EXCLUDE).filterNot { it.uri in existing }

    fun sha256(row: Row): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        checkNotNull(resolver.openInputStream(row.uri)).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }

    private fun query(pending: Int): List<Row> = MediaKind.entries.flatMap { query(it, pending) }

    private fun query(
        kind: MediaKind,
        pending: Int,
    ): List<Row> {
        val collection = MediaStoreSharedGallery.collectionOf(kind)
        val arguments =
            Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, pending)
                putString(
                    ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                )
                putStringArray(
                    ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                    arrayOf(context.packageName, MediaStoreSharedGallery.folderOf(kind)),
                )
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, MediaStore.MediaColumns._ID)
            }
        val columns =
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.IS_PENDING,
            )
        return checkNotNull(resolver.query(collection, columns, arguments, null)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        Row(
                            uri = ContentUris.withAppendedId(collection, cursor.getLong(0)),
                            name = cursor.getString(1),
                            mimeType = cursor.getString(2),
                            folder = cursor.getString(3),
                            pending = cursor.getInt(4) != 0,
                        ),
                    )
                }
            }
        }
    }
}
