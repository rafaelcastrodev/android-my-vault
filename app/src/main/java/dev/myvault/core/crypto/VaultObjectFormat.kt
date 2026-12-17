package dev.myvault.core.crypto

import dev.myvault.core.storage.ObjectNameGenerator
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.ReadableByteChannel

/** Physical object families; the code is part of the associated data (ADR 0008, D5). */
enum class ObjectKind(
    internal val code: String,
) {
    CONTENT("content"),
    THUMBNAIL("thumbnail"),
}

/** Envelope header: `"MVLT" | formatVersion (1) | keyId (4, big-endian)`. */
internal data class ObjectHeader(
    val formatVersion: Int,
    val keyId: Int,
)

/**
 * Framing of vault objects (ADR 0002). The envelope is not encrypted; the
 * format version is bound by the associated data and the key id only selects
 * which key attempts decryption.
 */
object VaultObjectFormat {
    const val CURRENT_VERSION: Int = 1
    const val HEADER_SIZE: Int = 9

    /**
     * Smallest Tink ciphertext for the content key parameters: header
     * (length byte, 32-byte salt, 7-byte nonce prefix) plus the tag of the
     * single final segment of an empty plaintext.
     */
    internal const val MIN_TINK_CIPHERTEXT_SIZE: Int = 40 + 16

    private val MAGIC = byteArrayOf('M'.code.toByte(), 'V'.code.toByte(), 'L'.code.toByte(), 'T'.code.toByte())
    private val SUPPORTED_VERSIONS = setOf(CURRENT_VERSION)
    private const val AAD_DOMAIN = "dev.myvault/v"

    internal fun encodeHeader(header: ObjectHeader): ByteArray =
        ByteBuffer
            .allocate(HEADER_SIZE)
            .put(MAGIC)
            .put(header.formatVersion.toByte())
            .putInt(header.keyId)
            .array()

    /** Validates a complete [HEADER_SIZE]-byte header. */
    internal fun decodeHeader(bytes: ByteArray): ObjectHeader {
        check(bytes.size == HEADER_SIZE)
        for (index in MAGIC.indices) {
            if (bytes[index] != MAGIC[index]) throw VaultCryptoException.InvalidFormat()
        }
        val buffer = ByteBuffer.wrap(bytes, MAGIC.size, HEADER_SIZE - MAGIC.size)
        val version = buffer.get().toInt() and 0xFF
        if (version !in SUPPORTED_VERSIONS) throw VaultCryptoException.UnsupportedVersion(version)
        return ObjectHeader(version, buffer.getInt())
    }

    internal fun readHeader(input: InputStream): ObjectHeader {
        val bytes = ByteArray(HEADER_SIZE)
        var read = 0
        while (read < HEADER_SIZE) {
            val count = input.read(bytes, read, HEADER_SIZE - read)
            if (count < 0) throw truncatedHeader(bytes, read)
            read += count
        }
        return decodeHeader(bytes)
    }

    internal fun readHeader(input: ReadableByteChannel): ObjectHeader {
        val buffer = ByteBuffer.allocate(HEADER_SIZE)
        while (buffer.hasRemaining()) {
            if (input.read(buffer) < 0) throw truncatedHeader(buffer.array(), buffer.position())
        }
        return decodeHeader(buffer.array())
    }

    /** A short header that is already not a vault object is reported as such. */
    private fun truncatedHeader(
        bytes: ByteArray,
        length: Int,
    ): VaultCryptoException {
        for (index in 0 until minOf(length, MAGIC.size)) {
            if (bytes[index] != MAGIC[index]) return VaultCryptoException.InvalidFormat()
        }
        return VaultCryptoException.Truncated()
    }

    /**
     * Associated data (ADR 0008, D5): three fields, each a 4-byte big-endian
     * length followed by its UTF-8 bytes:
     * `"dev.myvault/v<formatVersion>" | objectKind | objectName`.
     * The physical name binds the ciphertext to its file; moving bytes to
     * another object name or kind fails authentication.
     */
    internal fun associatedData(
        formatVersion: Int,
        kind: ObjectKind,
        objectName: String,
    ): ByteArray {
        require(ObjectNameGenerator.NAME_PATTERN.matches(objectName)) { "Invalid object name" }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            listOf(AAD_DOMAIN + formatVersion, kind.code, objectName).forEach { field ->
                val encoded = field.toByteArray(Charsets.UTF_8)
                out.writeInt(encoded.size)
                out.write(encoded)
            }
        }
        return bytes.toByteArray()
    }
}
