package dev.myvault.core.security

import androidx.annotation.WorkerThread
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * PIN slot file, version 1 (ADR 0003 option B as amended by ADR 0008 D1/D4):
 *
 * ```
 * header = "MVKS" | slotVersion (1) | kdfId (1) | iterations (4, big-endian) | salt (16)
 * K      = HMAC_{K_pin}( "dev.myvault/slot-kek" | PBKDF2-HMAC-SHA256(PIN, salt, iterations, 32) )
 * body   = iv (12) | AES-256-GCM_K(payload, aad = header)
 * tag    = HMAC_{K_pin}( "dev.myvault/slot-mac" | header | body )
 * file   = header | body | tag (32)
 * ```
 *
 * - `K_pin` never leaves the Keystore, so every PIN guess needs the device:
 *   the file alone does not allow an offline search.
 * - The PIN is validated only by the GCM tag: there is no separate verifier.
 * - `tag` does not depend on the PIN; it tells a tampered or foreign slot
 *   ([VaultKeyException.SlotCorrupted]) apart from a wrong PIN
 *   ([VaultKeyException.InvalidPin]) and is checked before any KDF work.
 * - The iteration count is a constant of the slot version, recorded in the
 *   header and checked on read.
 * - Both labels have the same length, so the two HMAC inputs never collide.
 */
internal object PinSlot {
    const val CURRENT_VERSION = 1
    const val KDF_PBKDF2_HMAC_SHA256 = 1

    /**
     * PBKDF2 iterations of slot version 1 (ADR 0008, D4): the OWASP floor.
     * The 300–500 ms target is not reachable at the floor on the target
     * device (~2.9 s per derivation, Bouncy Castle provider); the floor wins.
     */
    const val V1_ITERATIONS = 600_000

    const val SALT_SIZE = 16
    const val HEADER_SIZE = 4 + 1 + 1 + 4 + SALT_SIZE

    /** Slot files are a few hundred bytes; anything larger is not a slot. */
    const val MAX_FILE_SIZE = 64 * 1024

    private const val IV_SIZE = 12
    private const val GCM_TAG_SIZE = 16
    private val MAGIC = byteArrayOf('M'.code.toByte(), 'V'.code.toByte(), 'K'.code.toByte(), 'S'.code.toByte())
    private val KEK_LABEL = "dev.myvault/slot-kek".toByteArray(Charsets.US_ASCII)
    private val MAC_LABEL = "dev.myvault/slot-mac".toByteArray(Charsets.US_ASCII)

    class Header(
        val slotVersion: Int,
        val kdfId: Int,
        val iterations: Int,
        val salt: ByteArray,
    ) {
        fun encode(): ByteArray =
            ByteBuffer
                .allocate(HEADER_SIZE)
                .put(MAGIC)
                .put(slotVersion.toByte())
                .put(kdfId.toByte())
                .putInt(iterations)
                .put(salt)
                .array()
    }

    /**
     * Slot key `K` bound to one encoded [header] (and its salt). The caller
     * closes it to wipe the key.
     */
    class DerivedKey(
        val header: ByteArray,
        internal val key: ByteArray,
    ) : AutoCloseable {
        override fun close() = key.fill(0)
    }

    /** Draws a fresh salt and derives `K` (one PBKDF2 run, one Keystore HMAC). */
    @WorkerThread
    fun deriveNewKey(
        pin: Pin,
        slotKey: SlotKey,
        random: SecureRandom,
    ): DerivedKey {
        val salt = ByteArray(SALT_SIZE).also(random::nextBytes)
        val header = Header(CURRENT_VERSION, KDF_PBKDF2_HMAC_SHA256, V1_ITERATIONS, salt)
        return DerivedKey(header.encode(), deriveKey(pin, header, slotKey))
    }

    private fun deriveKey(
        pin: Pin,
        header: Header,
        slotKey: SlotKey,
    ): ByteArray {
        val stretched = PinKdf.derive(pin, header.salt, header.iterations)
        val message = KEK_LABEL + stretched
        try {
            return keystoreCall { slotKey.hmac(message) }
        } finally {
            stretched.fill(0)
            message.fill(0)
        }
    }

    /** Seals [payload] under [derived] and [slotKey]; returns the complete file. */
    @WorkerThread
    fun seal(
        payload: ByteArray,
        derived: DerivedKey,
        slotKey: SlotKey,
        random: SecureRandom,
    ): ByteArray {
        val iv = ByteArray(IV_SIZE).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derived.key, "AES"), GCMParameterSpec(GCM_TAG_SIZE * 8, iv))
        cipher.updateAAD(derived.header)
        val unsigned = derived.header + iv + cipher.doFinal(payload)
        return unsigned + keystoreCall { slotKey.hmac(MAC_LABEL + unsigned) }
    }

    /** Convenience: derive with a fresh salt, seal, wipe the derived key. */
    @WorkerThread
    fun seal(
        payload: ByteArray,
        pin: Pin,
        slotKey: SlotKey,
        random: SecureRandom,
    ): ByteArray = deriveNewKey(pin, slotKey, random).use { seal(payload, it, slotKey, random) }

    /** Opens a slot file with [pin]; returns the payload, which the caller wipes. */
    @WorkerThread
    fun open(
        file: ByteArray,
        pin: Pin,
        slotKey: SlotKey,
    ): ByteArray {
        val header = parseHeader(file)
        verifyTag(file, slotKey)
        val key = deriveKey(pin, header, slotKey)
        try {
            return decryptBody(file, key)
        } finally {
            key.fill(0)
        }
    }

    /**
     * Opens a file just sealed with [derived], without another PBKDF2 run:
     * verifies the written bytes before they replace the current slot.
     */
    @WorkerThread
    fun open(
        file: ByteArray,
        derived: DerivedKey,
        slotKey: SlotKey,
    ): ByteArray {
        parseHeader(file)
        if (!file.copyOfRange(0, HEADER_SIZE).contentEquals(derived.header)) throw VaultKeyException.SlotCorrupted()
        verifyTag(file, slotKey)
        return decryptBody(file, derived.key)
    }

    /**
     * Checks header and the PIN-independent tag (ADR 0008, D1) without any
     * KDF work: tells a usable slot from a corrupted or foreign one before the
     * user types a PIN.
     */
    @WorkerThread
    fun verify(
        file: ByteArray,
        slotKey: SlotKey,
    ) {
        parseHeader(file)
        verifyTag(file, slotKey)
    }

    private fun verifyTag(
        file: ByteArray,
        slotKey: SlotKey,
    ) {
        val unsignedEnd = file.size - SlotKey.MAC_SIZE
        val expected = keystoreCall { slotKey.hmac(MAC_LABEL + file.copyOfRange(0, unsignedEnd)) }
        if (!MessageDigest.isEqual(expected, file.copyOfRange(unsignedEnd, file.size))) {
            throw VaultKeyException.SlotCorrupted()
        }
    }

    private fun decryptBody(
        file: ByteArray,
        key: ByteArray,
    ): ByteArray =
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(GCM_TAG_SIZE * 8, file, HEADER_SIZE, IV_SIZE),
            )
            cipher.updateAAD(file, 0, HEADER_SIZE)
            val start = HEADER_SIZE + IV_SIZE
            cipher.doFinal(file, start, file.size - SlotKey.MAC_SIZE - start)
        } catch (_: AEADBadTagException) {
            throw VaultKeyException.InvalidPin()
        }

    /** Validates magic, version, KDF id, the version's iteration count and the size bounds. */
    fun parseHeader(file: ByteArray): Header {
        if (file.size < HEADER_SIZE || file.size > MAX_FILE_SIZE) throw VaultKeyException.SlotCorrupted()
        for (index in MAGIC.indices) {
            if (file[index] != MAGIC[index]) throw VaultKeyException.SlotCorrupted()
        }
        val buffer = ByteBuffer.wrap(file, MAGIC.size, HEADER_SIZE - MAGIC.size)
        val version = buffer.get().toInt() and 0xFF
        if (version != CURRENT_VERSION) throw VaultKeyException.UnsupportedSlotVersion(version)
        val kdfId = buffer.get().toInt() and 0xFF
        val iterations = buffer.getInt()
        if (kdfId != KDF_PBKDF2_HMAC_SHA256 || iterations != V1_ITERATIONS) throw VaultKeyException.SlotCorrupted()
        val salt = ByteArray(SALT_SIZE).also(buffer::get)
        if (file.size < HEADER_SIZE + IV_SIZE + GCM_TAG_SIZE + SlotKey.MAC_SIZE) throw VaultKeyException.SlotCorrupted()
        return Header(version, kdfId, iterations, salt)
    }

    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    /** Keystore errors become [VaultKeyException.KeystoreFailure]. */
    private inline fun <T> keystoreCall(block: () -> T): T =
        try {
            block()
        } catch (_: GeneralSecurityException) {
            throw VaultKeyException.KeystoreFailure()
        } catch (_: java.security.ProviderException) {
            throw VaultKeyException.KeystoreFailure()
        }
}
