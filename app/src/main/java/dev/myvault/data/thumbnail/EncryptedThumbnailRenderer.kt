package dev.myvault.data.thumbnail

import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.WorkerThread
import dev.myvault.data.media.AndroidThumbnailGenerator
import dev.myvault.data.media.ThumbnailBitmaps
import dev.myvault.domain.model.MediaKind
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Makes a thumbnail (WebP bytes) from the decrypted plaintext of a vault
 * content object, read through [SeekableByteChannel] (ADR 0013, D6/D7).
 * Returns `null` when no thumbnail can be made.
 */
fun interface ThumbnailRenderer {
    @WorkerThread
    fun render(
        plaintext: SeekableByteChannel,
        kind: MediaKind,
    ): ByteArray?
}

/**
 * ADR 0013, D7. Images: [ImageDecoder] over a proxy file descriptor
 * ([StorageManager.openProxyFileDescriptor]) whose reads are served from the
 * decrypting channel, so the decoder sees a seekable file without any
 * decrypted file on disk and the platform applies EXIF orientation and HEIF.
 * Videos: [MediaMetadataRetriever] over a [MediaDataSource] backed by the
 * same channel. The bitmap is compressed to WebP in memory and recycled, as
 * at import (ADR 0011, D1).
 */
class EncryptedThumbnailRenderer(
    private val storageManager: StorageManager,
    private val targetPx: Int = AndroidThumbnailGenerator.TARGET_PX,
    private val quality: Int = AndroidThumbnailGenerator.WEBP_QUALITY,
) : ThumbnailRenderer {
    override fun render(
        plaintext: SeekableByteChannel,
        kind: MediaKind,
    ): ByteArray? {
        val bitmap =
            try {
                when (kind) {
                    MediaKind.IMAGE -> decodeImage(plaintext)
                    MediaKind.VIDEO -> extractFrame(plaintext)
                }
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            } ?: return null
        return ThumbnailBitmaps.encodeWebp(bitmap, quality)
    }

    /** Visible for the platform validation test (D7). */
    @WorkerThread
    internal fun decodeImage(plaintext: SeekableByteChannel): Bitmap {
        val size = plaintext.size()
        val thread = HandlerThread(PROXY_THREAD).apply { start() }
        val callback = ChannelProxyCallback(plaintext, size)
        var opened = false
        try {
            // The decoder owns the descriptor and closes it when done, which releases the callback.
            val source =
                ImageDecoder.createSource {
                    val descriptor =
                        storageManager.openProxyFileDescriptor(
                            ParcelFileDescriptor.MODE_READ_ONLY,
                            callback,
                            Handler(thread.looper),
                        )
                    opened = true
                    AssetFileDescriptor(descriptor, 0, size)
                }
            return ThumbnailBitmaps.decodeImage(source, targetPx)
        } finally {
            // The release arrives on the handler thread; the decoder may also fail before opening.
            if (opened) callback.awaitRelease()
            thread.quitSafely()
        }
    }

    @WorkerThread
    internal fun extractFrame(plaintext: SeekableByteChannel): Bitmap? =
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(ChannelMediaDataSource(plaintext))
            ThumbnailBitmaps.extractFrame(retriever, targetPx)
        }

    /**
     * Serves reads of the proxy descriptor from [channel] on the handler
     * thread. Errors become `EIO`: the decoder fails, nothing is logged.
     */
    private class ChannelProxyCallback(
        private val channel: SeekableByteChannel,
        private val size: Long,
    ) : ProxyFileDescriptorCallback() {
        private val released = CountDownLatch(1)

        override fun onGetSize(): Long = size

        override fun onRead(
            offset: Long,
            size: Int,
            data: ByteArray,
        ): Int =
            try {
                readAt(channel, offset, ByteBuffer.wrap(data, 0, size))
            } catch (_: IOException) {
                throw ErrnoException(OP_READ, OsConstants.EIO)
            }

        override fun onRelease() {
            released.countDown()
        }

        fun awaitRelease() {
            released.await(RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
    }

    private class ChannelMediaDataSource(
        private val channel: SeekableByteChannel,
    ) : MediaDataSource() {
        private val size = channel.size()

        override fun readAt(
            position: Long,
            buffer: ByteArray,
            offset: Int,
            size: Int,
        ): Int {
            if (position >= this.size) return END_OF_STREAM
            if (size == 0) return 0
            return synchronized(channel) {
                val read = readAt(channel, position, ByteBuffer.wrap(buffer, offset, size))
                if (read == 0) END_OF_STREAM else read
            }
        }

        override fun getSize(): Long = size

        // The channel belongs to the caller of render().
        override fun close() = Unit
    }

    private companion object {
        const val PROXY_THREAD = "vault-thumbnail-proxy"
        const val OP_READ = "read"
        const val END_OF_STREAM = -1
        const val RELEASE_TIMEOUT_MS = 2_000L

        /** Fills [target] from [offset] until it is full or the plaintext ends; returns the bytes read. */
        fun readAt(
            channel: SeekableByteChannel,
            offset: Long,
            target: ByteBuffer,
        ): Int {
            channel.position(offset)
            var total = 0
            while (target.hasRemaining()) {
                val count = channel.read(target)
                if (count < 0) break
                total += count
            }
            return total
        }
    }
}
