package dev.myvault.core.security

import androidx.annotation.WorkerThread
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.Cipher

/**
 * Creates, opens and removes the biometric slot `keys/bio.slot` (ADR 0009,
 * D5). The [Cipher]s returned here go into a `BiometricPrompt.CryptoObject`;
 * the caller passes the authorized cipher back. No UI, nothing logged; file
 * and Keystore work runs on [dispatcher].
 */
class BiometricSlotManager(
    keyDirectory: File,
    private val keyStore: BiometricKeyStore,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val slotFile = File(keyDirectory, BIO_SLOT_FILE_NAME)

    sealed interface Preparation {
        data object NotEnabled : Preparation

        /** Authenticate [cipher] with `BiometricPrompt`, then call [open]. */
        class Ready(
            val cipher: Cipher,
        ) : Preparation

        /**
         * `K_bio` was invalidated or is missing, or the slot was unreadable:
         * slot and key were removed; only the PIN unlocks from now on.
         */
        data object Removed : Preparation
    }

    suspend fun isEnabled(): Boolean = withContext(dispatcher) { slotFile.isFile }

    /**
     * Removes any slot, generates a new `K_bio` and returns its ENCRYPT
     * cipher for the enrollment prompt.
     *
     * @throws BiometricSlotException.KeystoreFailure e.g. with no enrolled biometric.
     */
    suspend fun beginEnrollment(): Cipher =
        withContext(dispatcher) {
            slotFile.delete()
            keystoreCall { keyStore.newEncryptCipher() }
        }

    /** Seals [payload] with the authorized [cipher] and writes the slot atomically. */
    suspend fun completeEnrollment(
        cipher: Cipher,
        payload: ByteArray,
    ) = withContext(dispatcher) {
        val file = keystoreCall { BiometricSlot.seal(cipher, payload) }
        AtomicFiles.write(slotFile, file) { written ->
            val reread = written.readBytes()
            BiometricSlot.parseIv(reread)
            check(reread.contentEquals(file)) { "Biometric slot verification failed" }
        }
    }

    /**
     * Prepares a biometric unlock. Detects an invalidated `K_bio`
     * (`KeyPermanentlyInvalidatedException` at cipher initialization) before
     * any prompt is shown.
     *
     * @throws BiometricSlotException.KeystoreFailure for transient Keystore errors.
     */
    suspend fun prepareUnlock(): Preparation =
        withContext(dispatcher) {
            if (!slotFile.isFile) return@withContext Preparation.NotEnabled
            val iv =
                try {
                    BiometricSlot.parseIv(readSlot())
                } catch (_: BiometricSlotException.Corrupted) {
                    removeBlocking()
                    return@withContext Preparation.Removed
                }
            try {
                Preparation.Ready(keyStore.decryptCipher(iv))
            } catch (_: BiometricKeyInvalidatedException) {
                removeBlocking()
                Preparation.Removed
            } catch (_: GeneralSecurityException) {
                throw BiometricSlotException.KeystoreFailure()
            } catch (_: ProviderException) {
                throw BiometricSlotException.KeystoreFailure()
            }
        }

    /**
     * Decrypts the slot with the authorized [cipher]; returns the payload,
     * which the caller wipes. A slot that fails authentication is removed.
     *
     * @throws BiometricSlotException.Corrupted (slot removed) or [BiometricSlotException.KeystoreFailure].
     */
    suspend fun open(cipher: Cipher): ByteArray =
        withContext(dispatcher) {
            if (!slotFile.isFile) throw BiometricSlotException.Corrupted()
            try {
                keystoreCall { BiometricSlot.open(readSlot(), cipher) }
            } catch (e: BiometricSlotException.Corrupted) {
                removeBlocking()
                throw e
            }
        }

    /** Turns biometrics off: deletes the slot, then `K_bio`. No PIN needed (D5). */
    suspend fun disable() = withContext(dispatcher) { removeBlocking() }

    /** Same as [disable], for callers already on a worker thread (PIN slot rotation, first access). */
    @WorkerThread
    internal fun removeBlocking() {
        slotFile.delete()
        AtomicFiles.temporaryFor(slotFile).delete()
        try {
            keyStore.delete()
        } catch (_: GeneralSecurityException) {
            // The slot file is gone; an orphan K_bio protects nothing and is replaced on enrollment.
        } catch (_: ProviderException) {
            // Same as above.
        }
    }

    private fun readSlot(): ByteArray {
        if (slotFile.length() > BiometricSlot.MAX_FILE_SIZE) throw BiometricSlotException.Corrupted()
        return slotFile.readBytes()
    }

    private inline fun <T> keystoreCall(block: () -> T): T =
        try {
            block()
        } catch (e: BiometricSlotException) {
            throw e
        } catch (_: GeneralSecurityException) {
            throw BiometricSlotException.KeystoreFailure()
        } catch (_: ProviderException) {
            throw BiometricSlotException.KeystoreFailure()
        } catch (_: IllegalStateException) {
            // Cipher used without (or after) the authorized operation.
            throw BiometricSlotException.KeystoreFailure()
        }

    companion object {
        const val BIO_SLOT_FILE_NAME = "bio.slot"
    }
}
