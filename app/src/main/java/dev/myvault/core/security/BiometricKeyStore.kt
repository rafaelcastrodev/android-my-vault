package dev.myvault.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** `K_bio` is missing or was permanently invalidated (new enrollment, biometrics removed). */
class BiometricKeyInvalidatedException : GeneralSecurityException("Biometric key invalidated")

/**
 * Where `K_bio` lives (ADR 0009, D5). Production: [KeystoreBiometricKeyStore];
 * JVM tests supply a JCA key.
 */
interface BiometricKeyStore {
    /**
     * Generates a new `K_bio`, replacing any existing one, and returns an
     * AES/GCM ENCRYPT cipher. With the Keystore the cipher works only after a
     * `BiometricPrompt` authentication.
     */
    fun newEncryptCipher(): Cipher

    /**
     * DECRYPT cipher for [iv].
     *
     * @throws BiometricKeyInvalidatedException if the key is missing or invalidated.
     */
    fun decryptCipher(iv: ByteArray): Cipher

    fun delete()
}

/**
 * `K_bio` in the Android Keystore: AES-256-GCM, a `BIOMETRIC_STRONG`
 * authentication for every operation (timeout 0), invalidated when a
 * biometric is enrolled, usable only while the device is unlocked, no
 * StrongBox requirement.
 */
class KeystoreBiometricKeyStore(
    private val alias: String = DEFAULT_ALIAS,
) : BiometricKeyStore {
    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    override fun newEncryptCipher(): Cipher {
        delete()
        val spec =
            KeyGenParameterSpec
                .Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true)
                .setUnlockedDeviceRequired(true)
                .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(spec)
        val key = generator.generateKey()
        return Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key) }
    }

    override fun decryptCipher(iv: ByteArray): Cipher {
        val key = keyStore().getKey(alias, null) as? SecretKey ?: throw BiometricKeyInvalidatedException()
        return try {
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(BiometricSlot.GCM_TAG_BITS, iv))
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            throw BiometricKeyInvalidatedException()
        }
    }

    override fun delete() {
        val store = keyStore()
        if (store.containsAlias(alias)) store.deleteEntry(alias)
    }

    companion object {
        const val DEFAULT_ALIAS = "dev.myvault.bio_slot.v1"
        internal const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PROVIDER = "AndroidKeyStore"
    }
}
