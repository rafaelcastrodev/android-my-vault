package dev.myvault.data.media

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.WorkerThread
import androidx.core.net.toUri
import dev.myvault.domain.model.MediaKind
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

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
                    MediaKind.IMAGE -> decodeImage(uri.toUri())
                    MediaKind.VIDEO -> extractFrame(uri.toUri())
                }
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                // A pathological source must not take the import down with it.
                null
            } ?: return null
        return try {
            ByteArrayOutputStream(INITIAL_BUFFER).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, out)) return null
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun decodeImage(uri: Uri): Bitmap {
        val source = ImageDecoder.createSource(resolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            val height = info.size.height
            val longest = max(width, height)
            if (longest > targetPx) {
                val scale = targetPx.toDouble() / longest
                decoder.setTargetSize(
                    (width * scale).roundToInt().coerceAtLeast(1),
                    (height * scale).roundToInt().coerceAtLeast(1),
                )
            }
        }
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
                // Negative time: a representative frame chosen by the platform.
                retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetPx, targetPx)
            }
        }

    companion object {
        const val TARGET_PX = 512
        const val WEBP_QUALITY = 80
        private const val INITIAL_BUFFER = 64 * 1024
    }
}
