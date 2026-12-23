package dev.myvault.data.media

import android.content.ContentResolver
import android.content.Context
import android.content.IntentSender
import android.os.Process
import android.provider.MediaStore
import androidx.core.net.toUri
import dev.myvault.domain.model.MediaKind

/**
 * [OriginalDeletion] over MediaStore (ADR 0012, D1-A and D3), with no media
 * permission:
 *
 * - MediaStore image/video URI → itself;
 * - local Photo Picker URI of this user → `Images|Video.Media` row with the
 *   same id, by the detected type (the picker id is the MediaStore `_ID`,
 *   verified on the reference device);
 * - SAF document of the media or external storage providers →
 *   [MediaStore.getMediaUri];
 * - anything else → not deletable.
 *
 * The request is a permanent `createDeleteRequest`, not the trash; a batch
 * asks once for all its originals (ADR 0020, D2). Nothing is logged.
 */
class MediaStoreOriginalDeletion(
    private val context: Context,
    private val userId: Int = Process.myUid() / PER_USER_RANGE,
) : OriginalDeletion<IntentSender> {
    private val resolver: ContentResolver get() = context.contentResolver

    override fun target(
        sourceUri: String,
        kind: MediaKind,
    ): String? {
        val origin =
            when (val classified = SourceOriginClassifier.classify(sourceUri, userId)) {
                is SourceOrigin.StorageDocument -> mediaUriOf(classified.uri)
                else -> classified
            }
        return SourceOriginClassifier.mediaStoreItem(origin, kind)?.uri
    }

    override fun createRequest(targetUris: List<String>): IntentSender =
        MediaStore.createDeleteRequest(resolver, targetUris.map { it.toUri() }).intentSender

    /** SAF → MediaStore; the result must itself be a MediaStore image/video row. */
    private fun mediaUriOf(documentUri: String): SourceOrigin {
        val mediaUri =
            try {
                MediaStore.getMediaUri(context, documentUri.toUri())
            } catch (_: RuntimeException) {
                null
            } ?: return SourceOrigin.Unsupported
        return SourceOriginClassifier
            .classify(mediaUri.toString(), userId)
            .takeIf { it is SourceOrigin.MediaStoreItem }
            ?: SourceOrigin.Unsupported
    }

    private companion object {
        /** Uids per Android user (`UserHandle.PER_USER_RANGE`); `uid / range` is the user id. */
        const val PER_USER_RANGE = 100_000
    }
}
