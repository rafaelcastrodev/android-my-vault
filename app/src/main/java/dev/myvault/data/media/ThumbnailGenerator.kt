package dev.myvault.data.media

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.WorkerThread
import androidx.core.net.toUri
import dev.myvault.domain.model.MediaKind

/**
 * Produces the thumbnail of a source as WebP bytes, in memory (ADR 0011, D1).
 * Returns `null` when no thumbnail can be made; the import goes on without one.
 */
fun interface ThumbnailGenerator {
    @WorkerThread
    fun generate(
        uri: String,
        kind: MediaKind,
    ): ByteArray?
}

/**
 * Second read of the source (D1). Images: [ImageDecoder] decoding directly
 * to at most [targetPx] on the longest side (EXIF orientation and HEIF
 * handled by the platform). Videos: [MediaMetadataRetriever.getScaledFrameAtTime]
 * at a representative frame. The bitmap never leaves memory: it is
 * compressed to WebP into a byte array and recycled. No file is written.
 */
class AndroidThumbnailGenerator(
    private val resolver: ContentResolver,
    private val targetPx: Int = TARGET_PX,
    private val quality: Int = WEBP_QUALITY,
) : ThumbnailGenerator {
    override fun generate(
        uri: String,
        kind: MediaKind,
    ): ByteArray? {
        val bitmap =
            try {
                when (kind) {
                    MediaKind.IMAGE -> {
                        ThumbnailBitmaps.decodeImage(
                            ImageDecoder.createSource(resolver, uri.toUri()),
                            targetPx,
                        )
                    }

                    MediaKind.VIDEO -> {
                        extractFrame(uri.toUri())
                    }
                }
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                // A pathological source must not take the import down with it.
                null
            } ?: return null
        return ThumbnailBitmaps.encodeWebp(bitmap, quality)
    }

    private fun extractFrame(uri: Uri): Bitmap? =
        MediaMetadataRetriever().use { retriever ->
            val descriptor = resolver.openAssetFileDescriptor(uri, "r") ?: return null
            descriptor.use { afd ->
                if (afd.declaredLength < 0) {
                    retriever.setDataSource(afd.fileDescriptor)
                } else {
                    retriever.setDataSource(afd.fileDescriptor, afd.startOffset, afd.declaredLength)
                }
                ThumbnailBitmaps.extractFrame(retriever, targetPx)
            }
        }

    companion object {
        const val TARGET_PX = 512
        const val WEBP_QUALITY = 80
    }
}
