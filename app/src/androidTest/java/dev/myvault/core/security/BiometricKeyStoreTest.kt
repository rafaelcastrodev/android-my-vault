package dev.myvault.core.security

import android.os.Build
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * `K_bio` in the real Keystore (ADR 0009, D5). Needs at least one enrolled
 * `BIOMETRIC_STRONG` biometric (the device has a fingerprint); no prompt is
 * shown, so the key can be generated but never used here.
 */
@RunWith(AndroidJUnit4::class)
class BiometricKeyStoreTest {
    private val alias = "dev.myvault.test.${UUID.randomUUID()}"
    private val store = KeystoreBiometricKeyStore(alias)

    @After
    fun tearDown() = store.delete()

    private fun key(): SecretKey =
        KeyStore
            .getInstance("AndroidKeyStore")
            .apply {
                load(null)
            }.getKey(alias, null) as SecretKey

    @Test
    fun keyHasTheApprovedProtection() {
        store.newEncryptCipher()
        val key = key()
        assertNull("K_bio must not be exportable", key.encoded)
        val info =
            SecretKeyFactory
                .getInstance(
                    key.algorithm,
                    "AndroidKeyStore",
                ).getKeySpec(key, KeyInfo::class.java) as KeyInfo
        assertEquals(KeyProperties.KEY_ALGORITHM_AES, key.algorithm)
        assertEquals(256, info.keySize)
        assertEquals(KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT, info.purposes)
        assertEquals(listOf(KeyProperties.BLOCK_MODE_GCM), info.blockModes.toList())
        assertTrue(info.isUserAuthenticationRequired)
        assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG, info.userAuthenticationType)
        assertEquals(0, info.userAuthenticationValidityDurationSeconds)
        assertTrue(info.isInvalidatedByBiometricEnrollment)
        assertTrue(info.isUserAuthenticationRequirementEnforcedBySecureHardware)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            assertEquals(KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, info.securityLevel)
        } else {
            // The security level exists since API 31 (ADR 0023).
            @Suppress("DEPRECATION")
            assertTrue(info.isInsideSecureHardware)
        }
    }

    @Test
    fun keyCannotBeUsedWithoutBiometricAuthentication() {
        val cipher = store.newEncryptCipher()
        try {
            cipher.doFinal(ByteArray(16))
            fail("encryption succeeded without authentication")
        } catch (_: GeneralSecurityException) {
            // Expected: the operation is not authorized.
        } catch (_: IllegalStateException) {
            // Some providers report the missing authorization this way.
        }
    }

    @Test
    fun missingKeyIsReportedAsInvalidated() {
        store.delete()
        try {
            store.decryptCipher(ByteArray(BiometricSlot.IV_SIZE))
            fail("expected BiometricKeyInvalidatedException")
        } catch (_: BiometricKeyInvalidatedException) {
            // Expected.
        }
    }

    @Test
    fun newEnrollmentReplacesTheKey() {
        store.newEncryptCipher()
        val first = key()
        store.newEncryptCipher()
        val info =
            SecretKeyFactory
                .getInstance(
                    first.algorithm,
                    "AndroidKeyStore",
                ).getKeySpec(key(), KeyInfo::class.java) as KeyInfo
        assertEquals(256, info.keySize)
        assertEquals(
            1,
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.aliases().toList().count {
                it ==
                    alias
            },
        )
    }
}
