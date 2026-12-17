package dev.myvault.core.crypto

import androidx.annotation.WorkerThread
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.ReadableByteChannel
import java.nio.channels.SeekableByteChannel
import java.nio.channels.WritableByteChannel

/**
 * Encrypts and decrypts vault objects (ADR 0002, ADR 0008):
 * `"MVLT" | formatVersion | keyId | Tink AES-GCM-HKDF Streaming ciphertext`,
 * with associated data bound to the format version, object kind and
 * physical object name.
 *
 * - New objects use the primary key; reading selects the key by the
 *   envelope key id, so rotated keys stay readable.
 * - Tink draws a fresh random salt and nonce prefix for every ciphertext;
 *   no nonce is chosen by this class.
 * - All operations block and must run off the main thread. Streams and
 *   channels are not thread-safe. Closing a returned stream or channel
 *   closes the one passed in; for encryption, closing writes the final
 *   segment, and an unclosed object never authenticates.
 */
class VaultObjectCipher(
    private val keyset: ContentKeyset,
) {
    @WorkerThread
    fun newEncryptingStream(
        ciphertext: OutputStream,
        kind: ObjectKind,
        objectName: String,
    ): OutputStream {
        val (primitive, header) = primary()
        val aad = VaultObjectFormat.associatedData(header.formatVersion, kind, objectName)
        ciphertext.write(VaultObjectFormat.encodeHeader(header))
        return primitive.newEncryptingStream(ciphertext, aad)
    }

    @WorkerThread
    fun newEncryptingChannel(
        ciphertext: WritableByteChannel,
        kind: ObjectKind,
        objectName: String,
    ): WritableByteChannel {
        val (primitive, header) = primary()
        val aad = VaultObjectFormat.associatedData(header.formatVersion, kind, objectName)
        val buffer = ByteBuffer.wrap(VaultObjectFormat.encodeHeader(header))
        while (buffer.hasRemaining()) ciphertext.write(buffer)
        return primitive.newEncryptingChannel(ciphertext, aad)
    }

    /** Sequential decryption. Reads fail with [VaultCryptoException] on any integrity error. */
    @WorkerThread
    fun newDecryptingStream(
        ciphertext: InputStream,
        kind: ObjectKind,
        objectName: String,
    ): InputStream {
        val header = VaultObjectFormat.readHeader(ciphertext)
        val primitive = keyFor(header)
        val tracker = SourceTracker()
        val aad = VaultObjectFormat.associatedData(header.formatVersion, kind, objectName)
        val plaintext =
            tracker.mapErrors {
                primitive.newDecryptingStream(
                    TrackedInputStream(ciphertext, tracker),
                    aad,
                )
            }
        return DecryptingInputStream(plaintext, tracker)
    }

    @WorkerThread
    fun newDecryptingChannel(
        ciphertext: ReadableByteChannel,
        kind: ObjectKind,
        objectName: String,
    ): ReadableByteChannel {
        val header = VaultObjectFormat.readHeader(ciphertext)
        val primitive = keyFor(header)
        val tracker = SourceTracker()
        val aad = VaultObjectFormat.associatedData(header.formatVersion, kind, objectName)
        val plaintext =
            tracker.mapErrors {
                primitive.newDecryptingChannel(
                    TrackedReadableChannel(ciphertext, tracker),
                    aad,
                )
            }
        return DecryptingReadableChannel(plaintext, tracker)
    }

    /**
     * Random-access decryption over a whole object stored from position 0 of
     * [ciphertext]. Position and size of the returned channel are plaintext
     * offsets; each read authenticates only the segments it touches.
     */
    @WorkerThread
    fun newSeekableDecryptingChannel(
        ciphertext: SeekableByteChannel,
        kind: ObjectKind,
        objectName: String,
    ): SeekableByteChannel {
        ciphertext.position(0)
        val header = VaultObjectFormat.readHeader(ciphertext)
        val primitive = keyFor(header)
        if (ciphertext.size() < VaultObjectFormat.HEADER_SIZE + VaultObjectFormat.MIN_TINK_CIPHERTEXT_SIZE) {
            throw VaultCryptoException.Truncated()
        }
        val tracker = SourceTracker()
        val aad = VaultObjectFormat.associatedData(header.formatVersion, kind, objectName)
        val body = OffsetSeekableChannel(ciphertext, VaultObjectFormat.HEADER_SIZE.toLong(), tracker)
        val plaintext = tracker.mapErrors { primitive.newSeekableDecryptingChannel(body, aad) }
        return DecryptingSeekableChannel(plaintext, tracker)
    }

    /**
     * Upper bound of the stored size of a new object holding [plaintextSize]
     * bytes, with the primary key: envelope, Tink header, plaintext and one
     * tag per segment. Exceeds the exact size by at most one tag (16 bytes).
     */
    fun ciphertextSizeUpperBound(plaintextSize: Long): Long {
        require(plaintextSize >= 0) { "plaintextSize must not be negative" }
        val segmentSize = checkNotNull(keyset.segmentSizeBytes(keyset.primaryKeyId)).toLong()
        val plaintextPerSegment = segmentSize - TAG_SIZE
        val segments = (plaintextSize + TINK_HEADER_SIZE) / plaintextPerSegment + 1
        return VaultObjectFormat.HEADER_SIZE + TINK_HEADER_SIZE + plaintextSize + segments * TAG_SIZE
    }

    private fun primary() =
        checkNotNull(keyset.primitive(keyset.primaryKeyId)) to
            ObjectHeader(VaultObjectFormat.CURRENT_VERSION, keyset.primaryKeyId)

    private fun keyFor(header: ObjectHeader) =
        keyset.primitive(header.keyId) ?: throw VaultCryptoException.KeyNotFound()

    private companion object {
        /** Tink header for 32-byte keys: length byte, salt (32), nonce prefix (7). */
        const val TINK_HEADER_SIZE = 40L
        const val TAG_SIZE = 16L
    }
}
