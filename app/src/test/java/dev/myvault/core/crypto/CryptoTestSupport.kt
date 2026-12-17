package dev.myvault.core.crypto

import dev.myvault.core.storage.ObjectNameGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel

/** Small segments so multi-segment layouts stay cheap in tests (Tink minimum is far below). */
const val TEST_SEGMENT_SIZE = 4096

/** Tink header for 32-byte keys: length byte, salt (32), nonce prefix (7). */
const val TINK_HEADER_SIZE = 40
const val TAG_SIZE = 16

val names = ObjectNameGenerator()

/** Deterministic, non-repeating test content: byte at any offset is computable. */
fun byteAt(offset: Long): Byte {
    var z = (offset ushr 3) * -0x61c8864680b583ebL
    z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
    z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
    z = z xor (z ushr 31)
    return (z ushr ((offset and 7).toInt() * 8)).toByte()
}

fun content(size: Int): ByteArray = ByteArray(size) { byteAt(it.toLong()) }

/** Plaintext stream of [size] bytes of [byteAt], without holding it in memory. */
class GeneratedInputStream(
    private val size: Long,
) : InputStream() {
    private var position = 0L

    override fun read(): Int = if (position >= size) -1 else byteAt(position++).toInt() and 0xFF

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (position >= size) return -1
        val count = minOf(len.toLong(), size - position).toInt()
        for (i in 0 until count) b[off + i] = byteAt(position + i)
        position += count
        return count
    }
}

fun VaultObjectCipher.encrypt(
    plaintext: ByteArray,
    name: String,
    kind: ObjectKind = ObjectKind.CONTENT,
): ByteArray {
    val out = ByteArrayOutputStream()
    newEncryptingStream(out, kind, name).use { it.write(plaintext) }
    return out.toByteArray()
}

fun VaultObjectCipher.decrypt(
    ciphertext: ByteArray,
    name: String,
    kind: ObjectKind = ObjectKind.CONTENT,
): ByteArray = newDecryptingStream(ByteArrayInputStream(ciphertext), kind, name).use { it.readBytes() }

fun VaultObjectCipher.decryptSeekable(
    ciphertext: ByteArray,
    name: String,
    kind: ObjectKind = ObjectKind.CONTENT,
): ByteArray =
    newSeekableDecryptingChannel(InMemorySeekableChannel(ciphertext), kind, name).use { channel ->
        val out = ByteArray(channel.size().toInt())
        val buffer = ByteBuffer.wrap(out)
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) break
        }
        check(channel.read(ByteBuffer.allocate(1)) == -1)
        out
    }

inline fun <reified T : Throwable> assertThrowsType(block: () -> Any?): T {
    val result =
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw AssertionError("expected ${T::class.simpleName}, got ${e::class.simpleName}: ${e.message}", e)
        }
    fail("expected ${T::class.simpleName}, got result $result")
    throw AssertionError()
}

fun assertCryptoFailure(
    expected: Class<out VaultCryptoException>,
    message: String = "",
    block: () -> Unit,
) {
    try {
        block()
    } catch (e: VaultCryptoException) {
        assertEquals(message, expected, e.javaClass)
        return
    }
    fail("$message: expected ${expected.simpleName}, decryption succeeded")
}

/** Reads until [buffer] is full or the channel ends. */
fun java.nio.channels.ReadableByteChannel.readFully(buffer: ByteBuffer) {
    while (buffer.hasRemaining()) {
        if (read(buffer) < 0) return
    }
}

/** Read-only in-memory channel. */
class InMemorySeekableChannel(
    private val data: ByteArray,
) : SeekableByteChannel {
    private var position = 0L
    private var open = true

    override fun read(dst: ByteBuffer): Int {
        if (!open) throw java.nio.channels.ClosedChannelException()
        if (position >= data.size) return -1
        val count = minOf(dst.remaining().toLong(), data.size - position).toInt()
        dst.put(data, position.toInt(), count)
        position += count
        return count
    }

    override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()

    override fun position(): Long = position

    override fun position(newPosition: Long): SeekableByteChannel {
        position = newPosition
        return this
    }

    override fun size(): Long = data.size.toLong()

    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

    override fun isOpen(): Boolean = open

    override fun close() {
        open = false
    }
}

/** Source that fails with [failure] once [failAfter] bytes have been served. */
class FailingInputStream(
    private val data: ByteArray,
    private val failAfter: Int,
    private val failure: IOException,
) : InputStream() {
    private var position = 0

    override fun read(): Int {
        if (position >= failAfter) throw failure
        return if (position >= data.size) -1 else data[position++].toInt() and 0xFF
    }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (position >= failAfter) throw failure
        if (position >= data.size) return -1
        val count = minOf(len, data.size - position, failAfter - position)
        System.arraycopy(data, position, b, off, count)
        position += count
        return count
    }
}
