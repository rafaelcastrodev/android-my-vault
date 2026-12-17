package dev.myvault.core.security

import androidx.annotation.WorkerThread
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.security.auth.DestroyFailedException

/** PBKDF2-HMAC-SHA256 of the platform JCA (ADR 0003, ADR 0008 D4). */
internal object PinKdf {
    const val ALGORITHM = "PBKDF2WithHmacSHA256"
    const val KEY_SIZE_BITS = 256

    /** Derives a 256-bit key; the caller wipes the result. CPU-bound, hundreds of ms. */
    @WorkerThread
    fun derive(
        pin: Pin,
        salt: ByteArray,
        iterations: Int,
    ): ByteArray {
        val spec = PBEKeySpec(pin.chars(), salt, iterations, KEY_SIZE_BITS)
        try {
            val secret = SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec)
            try {
                return secret.encoded
            } finally {
                try {
                    secret.destroy()
                } catch (_: DestroyFailedException) {
                    // Best effort: some providers do not support destroy.
                }
            }
        } finally {
            spec.clearPassword()
        }
    }
}
