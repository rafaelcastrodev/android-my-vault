package dev.myvault.core.crypto

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.NonWritableChannelException
import java.nio.channels.ReadableByteChannel
import java.nio.channels.SeekableByteChannel
import java.security.GeneralSecurityException

/**
 * Records I/O failures of the ciphertext source, so that a storage error is
 * rethrown as itself instead of being reported as an authentication failure
 * (Tink's keyset wrapper replaces source errors on the first read with a
 * generic "no matching key" error).
 */
internal class SourceTracker {
    var failure: IOException? = null
        private set
    var bytesRead: Long = 0
        private set
    var reachedEnd: Boolean = false
        private set

    fun <T> track(block: () -> T): T =
        try {
            block()
        } catch (e: IOException) {
            failure = failure ?: e
            throw e
        }

    fun count(read: Int): Int {
        if (read < 0) reachedEnd = true else bytesRead += read
        return read
    }

    /**
     * Maps any failure raised while decrypting to the source error, a typed
     * truncation (source ended before a complete Tink header) or an
     * authentication failure. Never maps a failure to end of stream.
     */
    fun <T> mapErrors(block: () -> T): T =
        try {
            block()
        } catch (e: VaultCryptoException) {
            throw e
        } catch (e: IOException) {
            throw translate(e)
        } catch (e: GeneralSecurityException) {
            throw translate(e)
        }

    private fun translate(e: Exception): IOException {
        failure?.let { return it }
        if (e is java.nio.channels.ClosedChannelException) return e
        if (reachedEnd &&
            bytesRead < VaultObjectFormat.MIN_TINK_CIPHERTEXT_SIZE
        ) {
            return VaultCryptoException.Truncated()
        }
        return VaultCryptoException.AuthenticationFailed()
    }
}

/** Ciphertext source after the envelope header, with I/O failures recorded. */
internal class TrackedInputStream(
    private val source: InputStream,
    private val tracker: SourceTracker,
) : InputStream() {
    override fun read(): Int =
        tracker.track {
            val value = source.read()
            tracker.count(if (value < 0) -1 else 1)
            value
        }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int = tracker.track { tracker.count(source.read(b, off, len)) }

    override fun available(): Int = tracker.track { source.available() }

    override fun close() = source.close()
}

internal class TrackedReadableChannel(
    private val source: ReadableByteChannel,
    private val tracker: SourceTracker,
) : ReadableByteChannel {
    override fun read(dst: ByteBuffer): Int = tracker.track { tracker.count(source.read(dst)) }

    override fun isOpen(): Boolean = source.isOpen

    override fun close() = source.close()
}

/**
 * Read-only view of [base] that hides the first [offset] bytes (the
 * envelope header): Tink's seekable decrypter expects its own header at
 * position 0. Not encryption; framing only.
 */
internal class OffsetSeekableChannel(
    private val base: SeekableByteChannel,
    private val offset: Long,
    private val tracker: SourceTracker,
) : SeekableByteChannel {
    override fun read(dst: ByteBuffer): Int = tracker.track { base.read(dst) }

    override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()

    override fun position(): Long = tracker.track { base.position() - offset }

    override fun position(newPosition: Long): SeekableByteChannel {
        require(newPosition >= 0) { "Negative position" }
        tracker.track { base.position(newPosition + offset) }
        return this
    }

    override fun size(): Long = tracker.track { base.size() - offset }

    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

    override fun isOpen(): Boolean = base.isOpen

    override fun close() = base.close()
}

/** Plaintext stream with typed errors. */
internal class DecryptingInputStream(
    private val plaintext: InputStream,
    private val tracker: SourceTracker,
) : InputStream() {
    override fun read(): Int = tracker.mapErrors { plaintext.read() }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int = tracker.mapErrors { plaintext.read(b, off, len) }

    override fun available(): Int = tracker.mapErrors { plaintext.available() }

    override fun close() = plaintext.close()
}

internal class DecryptingReadableChannel(
    private val plaintext: ReadableByteChannel,
    private val tracker: SourceTracker,
) : ReadableByteChannel {
    override fun read(dst: ByteBuffer): Int = tracker.mapErrors { plaintext.read(dst) }

    override fun isOpen(): Boolean = plaintext.isOpen

    override fun close() = plaintext.close()
}

/**
 * Plaintext seekable channel with typed errors. Positions and [size] are in
 * plaintext bytes; each read decrypts and authenticates only the segments
 * it touches. Tink can only report the size after it has matched the key on
 * a read, so [size] performs a one-byte probe at position 0 when needed.
 */
internal class DecryptingSeekableChannel(
    private val plaintext: SeekableByteChannel,
    private val tracker: SourceTracker,
) : SeekableByteChannel {
    private var probed = false

    override fun read(dst: ByteBuffer): Int =
        tracker.mapErrors {
            val read = plaintext.read(dst)
            if (read != 0) probed = true
            read
        }

    override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()

    /** Tink reports -1 until a position is set or the key is matched; that is position 0. */
    override fun position(): Long = tracker.mapErrors { plaintext.position().coerceAtLeast(0) }

    override fun position(newPosition: Long): SeekableByteChannel {
        require(newPosition >= 0) { "Negative position" }
        tracker.mapErrors { plaintext.position(newPosition) }
        return this
    }

    override fun size(): Long =
        tracker.mapErrors {
            if (!probed) {
                val saved = plaintext.position().coerceAtLeast(0)
                plaintext.position(0)
                plaintext.read(ByteBuffer.allocate(1))
                plaintext.position(saved)
                probed = true
            }
            plaintext.size()
        }

    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

    override fun isOpen(): Boolean = plaintext.isOpen

    override fun close() = plaintext.close()
}
