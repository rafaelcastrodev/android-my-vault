package dev.myvault.data.viewer

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.storage.StorageManager
import dev.myvault.core.storage.ChannelImageSource
import java.nio.channels.SeekableByteChannel

class BitmapPhotoDecoder(
    private val storage: StorageManager,
    val budget: PhotoBudget,
) : PhotoDecoder<Bitmap> {
    override fun decode(
        channel: SeekableByteChannel,
        canRead: () -> Boolean,
    ): Bitmap =
        ChannelImageSource(storage, channel, canRead).use { proxy ->
            val bitmap =
                ImageDecoder.decodeBitmap(proxy.source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    decoder.setOnPartialImageListener { false }
                    val (width, height) = budget.size(info.size.width, info.size.height)
                    decoder.setTargetSize(width, height)
                }
            try {
                proxy.checkReads()
                check(bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.allocationByteCount <= budget.bytes)
                bitmap
            } catch (error: Throwable) {
                bitmap.recycle()
                throw error
            }
        }

    override fun discard(image: Bitmap) = image.recycle()
}
