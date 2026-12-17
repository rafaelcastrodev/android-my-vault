package dev.myvault.core.security

import androidx.annotation.WorkerThread
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher

/**
 * Typed failures of the biometric slot (ADR 0009, D5). Fixed messages, no
 * cause attached.
 */
sealed class BiometricSlotException(
    message: String,
) : Exception(message) {
    /** Malformed, truncated, tampered or unsupported slot file. */
    class Corrupted : BiometricSlotException("Biometric slot cannot be read")

    /** The Keystore refused the operation (not authenticated, hardware error, no enrolled biometric). */
    class KeystoreFailure : BiometricSlotException("Biometric key operation failed")
}

/**
 * Biometric slot file, version 1 (ADR 0003 option B, ADR 0009 D5):
 *
 * ```
 * header = "MVKB" | slotVersion (1) = 1
 * file   = header | iv (12) | AES-256-GCM_{K_bio}(payload v1, aad = header)
 * ```
 *
 * `K_bio` lives in the Keystore and needs a `BIOMETRIC_STRONG`
 * authentication per operation, so [seal] and [open] receive a [Cipher]
 * already authorized through `BiometricPrompt.CryptoObject`. The Keystore
 * chooses the IV when encrypting. The payload is the same one sealed by the
 * PIN slot (ADR 0008, D2).
 */
internal object BiometricSlot {
    const val CURRENT_VERSION = 1
    const val HEADER_SIZE = 5
    const val IV_SIZE = 12
    const val GCM_TAG_BITS = 128
    private const val GCM_TAG_SIZE = GCM_TAG_BITS / 8

    /** Slot files are a few hundred bytes; anything larger is not a slot. */
    const val MAX_FILE_SIZE = 64 * 1024

    private val HEADER =
        byteArrayOf(
            'M'.code.toByte(),
            'V'.code.toByte(),
            'K'.code.toByte(),
            'B'.code.toByte(),
            CURRENT_VERSION.toByte(),
        )

    fun header(): ByteArray = HEADER.copyOf()

    /** Encrypts [payload] with an authorized ENCRYPT [cipher]; returns the complete file. */
    @WorkerThread
    fun seal(
        cipher: Cipher,
        payload: ByteArray,
    ): ByteArray {
        cipher.updateAAD(HEADER)
        val ciphertext = cipher.doFinal(payload)
        val iv = cipher.iv
        if (iv == null || iv.size != IV_SIZE) throw BiometricSlotException.KeystoreFailure()
        return HEADER + iv + ciphertext
    }

    /** Validates header and size; returns the IV needed to initialize the DECRYPT cipher. */
    fun parseIv(file: ByteArray): ByteArray {
        if (file.size < HEADER_SIZE + IV_SIZE + GCM_TAG_SIZE + 1 || file.size > MAX_FILE_SIZE) {
            throw BiometricSlotException.Corrupted()
        }
        for (index in HEADER.indices) if (file[index] != HEADER[index]) throw BiometricSlotException.Corrupted()
        return file.copyOfRange(HEADER_SIZE, HEADER_SIZE + IV_SIZE)
    }

    /** Decrypts with an authorized DECRYPT [cipher]; returns the payload, which the caller wipes. */
    @WorkerThread
    fun open(
        file: ByteArray,
        cipher: Cipher,
    ): ByteArray {
        parseIv(file)
        try {
            cipher.updateAAD(file, 0, HEADER_SIZE)
            val start = HEADER_SIZE + IV_SIZE
            return cipher.doFinal(file, start, file.size - start)
        } catch (_: AEADBadTagException) {
            throw BiometricSlotException.Corrupted()
        }
    }
}
