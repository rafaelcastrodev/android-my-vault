package dev.myvault.core.security

import java.nio.ByteBuffer

/**
 * Protected key payload (ADR 0008, D2), the plaintext sealed by every slot:
 * `payloadVersion (1) | databaseKey (32) | keysetLength (4, big-endian) | keyset`.
 * The database key is independent of the content keyset. Both arrays held
 * here are wiped by [wipe].
 */
internal class KeyPayload(
    val databaseKey: ByteArray,
    val serializedKeyset: ByteArray,
) {
    init {
        require(databaseKey.size == DATABASE_KEY_SIZE) { "Invalid database key size" }
        require(serializedKeyset.isNotEmpty()) { "Empty keyset" }
    }

    /** Encoded payload; the caller wipes it. */
    fun encode(): ByteArray =
        ByteBuffer
            .allocate(1 + DATABASE_KEY_SIZE + 4 + serializedKeyset.size)
            .put(VERSION.toByte())
            .put(databaseKey)
            .putInt(serializedKeyset.size)
            .put(serializedKeyset)
            .array()

    fun wipe() {
        databaseKey.fill(0)
        serializedKeyset.fill(0)
    }

    companion object {
        const val VERSION = 1
        const val DATABASE_KEY_SIZE = 32

        /** Returns copies of the fields; `null` if [bytes] is not a valid v1 payload. */
        fun decode(bytes: ByteArray): KeyPayload? {
            if (bytes.size < 1 + DATABASE_KEY_SIZE + 4 + 1) return null
            val buffer = ByteBuffer.wrap(bytes)
            if (buffer.get().toInt() and 0xFF != VERSION) return null
            val databaseKey = ByteArray(DATABASE_KEY_SIZE).also(buffer::get)
            val keysetLength = buffer.getInt()
            if (keysetLength <= 0 || keysetLength != buffer.remaining()) {
                databaseKey.fill(0)
                return null
            }
            val keyset = ByteArray(keysetLength).also(buffer::get)
            return KeyPayload(databaseKey, keyset)
        }
    }
}
