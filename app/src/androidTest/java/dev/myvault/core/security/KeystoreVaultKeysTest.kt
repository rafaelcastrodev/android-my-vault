package dev.myvault.core.security

import android.os.Build
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.storage.ObjectNameGenerator
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/** PIN slot with the real Android Keystore `K_pin` (ADR 0008, D1). */
@RunWith(AndroidJUnit4::class)
class KeystoreVaultKeysTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "dev.myvault.test.${UUID.randomUUID()}"
    private val directory = File(context.noBackupFilesDir, "test-keys-${UUID.randomUUID()}")
    private val store = KeystoreSlotKeyStore(alias)
    private val manager = VaultKeyManager(directory, store)
    private val names = ObjectNameGenerator()

    @After
    fun tearDown() {
        store.delete()
        directory.deleteRecursively()
    }

    private fun pin(digits: String) = Pin.of(digits.toCharArray())

    private inline fun <reified T : VaultKeyException> assertFails(block: () -> Unit) {
        try {
            block()
        } catch (e: VaultKeyException) {
            if (e is T) return
            fail("expected ${T::class.simpleName}, got ${e::class.simpleName}")
        }
        fail("expected ${T::class.simpleName}, nothing thrown")
    }

    @Test
    fun keystoreKeyHasExpectedProtection() =
        runBlocking<Unit> {
            manager.create(pin("802613")).close()
            val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(alias, null) as SecretKey
            assertEquals(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, key.algorithm)
            assertNull("K_pin must not be exportable", key.encoded)
            val info =
                SecretKeyFactory
                    .getInstance(
                        key.algorithm,
                        "AndroidKeyStore",
                    ).getKeySpec(key, KeyInfo::class.java) as KeyInfo
            assertEquals(256, info.keySize)
            assertFalse(info.isUserAuthenticationRequired)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                assertTrue(
                    info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                        info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX,
                )
            } else {
                // The security level exists since API 31 (ADR 0023).
                @Suppress("DEPRECATION")
                assertTrue(info.isInsideSecureHardware)
            }
            assertEquals(KeyProperties.PURPOSE_SIGN, info.purposes)
        }

    @Test
    fun slotRoundTripsWithRealKeystore() =
        runBlocking<Unit> {
            assertFalse(manager.isInitialized())
            val created = manager.create(pin("802613"))
            val name = names.next()
            val out = ByteArrayOutputStream()
            created.objectCipher
                .newEncryptingStream(
                    out,
                    ObjectKind.CONTENT,
                    name,
                ).use { it.write(ByteArray(300_000) { 7 }) }

            val unlocked = manager.unlock(pin("802613"))
            assertArrayEquals(created.copyDatabaseKey(), unlocked.copyDatabaseKey())
            val plaintext =
                unlocked.objectCipher
                    .newDecryptingStream(ByteArrayInputStream(out.toByteArray()), ObjectKind.CONTENT, name)
                    .use { it.readBytes() }
            assertArrayEquals(ByteArray(300_000) { 7 }, plaintext)
            assertEquals(listOf(VaultKeyManager.PIN_SLOT_FILE_NAME), directory.list()!!.toList())
        }

    @Test
    fun wrongPinDoesNotUnlock() =
        runBlocking<Unit> {
            manager.create(pin("802613")).close()
            assertFails<VaultKeyException.InvalidPin> { runBlocking { manager.unlock(pin("802614")) } }
            assertFails<VaultKeyException.InvalidPin> { runBlocking { manager.unlock(pin("000000")) } }
            manager.unlock(pin("802613")).close()
        }

    @Test
    fun changePinKeepsKeysAndRejectsOldPin() =
        runBlocking<Unit> {
            val created = manager.create(pin("802613"))
            manager.changePin(pin("802613"), pin("591847"))
            assertFails<VaultKeyException.InvalidPin> { runBlocking { manager.unlock(pin("802613")) } }
            val unlocked = manager.unlock(pin("591847"))
            assertArrayEquals(created.copyDatabaseKey(), unlocked.copyDatabaseKey())
            assertEquals(created.contentKeyset.keyIds, unlocked.contentKeyset.keyIds)
            assertNotNull(store.get())
        }

    @Test
    fun rotationPersistsThroughRealKeystore() =
        runBlocking<Unit> {
            val created = manager.create(pin("802613"))
            val rotated = manager.rotateContentKey(pin("802613"))
            assertNotEquals(created.contentKeyset.primaryKeyId, rotated.contentKeyset.primaryKeyId)
            val unlocked = manager.unlock(pin("802613"))
            assertEquals(rotated.contentKeyset.keyIds, unlocked.contentKeyset.keyIds)
        }

    @Test
    fun deletedKeystoreKeyMakesVaultUnavailable() =
        runBlocking<Unit> {
            manager.create(pin("802613")).close()
            store.delete()
            assertNull(store.get())
            assertFails<VaultKeyException.KeyUnavailable> { runBlocking { manager.unlock(pin("802613")) } }
        }

    @Test
    fun slotSealedByAnotherKeystoreKeyIsRejected() =
        runBlocking<Unit> {
            manager.create(pin("802613")).close()
            store.create()
            assertFails<VaultKeyException.SlotCorrupted> { runBlocking { manager.unlock(pin("802613")) } }
        }

    @Test
    fun platformPbkdf2MatchesIndependentReference() {
        // Same vector as the JVM test: Python hashlib.pbkdf2_hmac('sha256', b'123456', bytes(range(16)), 1000, 32)
        val expected = "6e3849111be8d3070634220666e93c55dbfd75e923f34d35716805464c0a7eaf"
        val derived = PinKdf.derive(pin("123456"), ByteArray(16) { it.toByte() }, 1000)
        assertEquals(expected, derived.joinToString("") { "%02x".format(it) })
    }
}
