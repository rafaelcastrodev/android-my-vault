package dev.myvault.data.media

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import androidx.annotation.WorkerThread
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bitmap steps shared by thumbnail generation at import (ADR 0011, D1) and
 * regeneration from the encrypted copy (ADR 0013, D7). Everything stays in
 * memory; no file is written.
 */
internal object ThumbnailBitmaps {
    /** [ImageDecoder] straight to at most [targetPx] on the longest side, software allocator, EXIF orientation applied. */
    @WorkerThread
    fun decodeImage(
        source: ImageDecoder.Source,
        targetPx: Int,
    ): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val (width, height) = scaledSize(info.size.width, info.size.height, targetPx)
            if (width != info.size.width || height != info.size.height) decoder.setTargetSize(width, height)
        }

    /** A representative frame (negative time: chosen by the platform), scaled to at most [targetPx]. */
    @WorkerThread
    fun extractFrame(
        retriever: MediaMetadataRetriever,
        targetPx: Int,
    ): Bitmap? = retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetPx, targetPx)

    /** Lossy WebP into a byte array; recycles [bitmap]. `null` if the encoder refuses it. */
    @WorkerThread
    fun encodeWebp(
        bitmap: Bitmap,
        quality: Int,
    ): ByteArray? =
        try {
            ByteArrayOutputStream(INITIAL_BUFFER).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, out)) null else out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }

    /** Size that fits [width]×[height] into [targetPx] on the longest side, never upscaling. */
    fun scaledSize(
        width: Int,
        height: Int,
        targetPx: Int,
    ): Pair<Int, Int> {
        val longest = max(width, height)
        if (longest <= targetPx) return width to height
        val scale = targetPx.toDouble() / longest
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    private const val INITIAL_BUFFER = 64 * 1024
}
