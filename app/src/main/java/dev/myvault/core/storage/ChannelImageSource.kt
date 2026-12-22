package dev.myvault.core.storage

import android.content.res.AssetFileDescriptor
import android.graphics.ImageDecoder
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.WorkerThread
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A seekable FUSE descriptor, without a plaintext file. The caller owns the channel. */
class ChannelImageSource(
    storageManager: StorageManager,
    private val channel: SeekableByteChannel,
    private val canRead: () -> Boolean = { true },
) : Closeable {
    private val thread = HandlerThread("vault-image-proxy").apply { start() }
    private var descriptor: ParcelFileDescriptor? = null
    private var closed = false
    private val released = CountDownLatch(1)

    @Volatile private var failed = false

    val source: ImageDecoder.Source =
        ImageDecoder.createSource {
            synchronized(this) {
                check(!closed)
                val size = channel.size()
                val proxy =
                    storageManager.openProxyFileDescriptor(
                        ParcelFileDescriptor.MODE_READ_ONLY,
                        object : ProxyFileDescriptorCallback() {
                            override fun onGetSize(): Long = size

                            override fun onRelease() {
                                released.countDown()
                            }

                            override fun onRead(
                                offset: Long,
                                size: Int,
                                data: ByteArray,
                            ): Int =
                                try {
                                    check(canRead())
                                    synchronized(channel) {
                                        channel.position(offset)
                                        val buffer = ByteBuffer.wrap(data, 0, size)
                                        var total = 0
                                        while (buffer.hasRemaining()) {
                                            check(canRead())
                                            val count = channel.read(buffer)
                                            if (count < 0) break
                                            check(count > 0)
                                            total += count
                                        }
                                        total
                                    }
                                } catch (_: Exception) {
                                    failed = true
                                    throw ErrnoException("read", OsConstants.EIO)
                                }
                        },
                        Handler(thread.looper),
                    )
                descriptor = proxy
                AssetFileDescriptor(proxy, 0, size)
            }
        }

    /** A decoder must not accept a partial image after an authenticated read failed. */
    fun checkReads() {
        check(!failed && canRead()) { "Image unavailable" }
    }

    @WorkerThread
    override fun close() {
        try {
            val opened =
                synchronized(this) {
                    closed = true
                    val previous = descriptor
                    descriptor = null
                    previous?.close()
                    previous != null
                }
            // Preserve M8's release handshake: FUSE can post onRelease after decoder.close().
            if (opened) released.await(2_000, TimeUnit.MILLISECONDS)
        } finally {
            thread.quitSafely()
        }
    }
}
