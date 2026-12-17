package dev.myvault.core.security

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** M4 additions to the key manager: slot check without PIN and the biometric slot lifecycle (D5, D6). */
class VaultKeyManagerSlotsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val store = FakeSlotKeyStore()
    private val bioStore = FakeBiometricKeyStore()
    private val keyDirectory by lazy { File(folder.root, "vault/keys") }
    private val bio by lazy { BiometricSlotManager(keyDirectory, bioStore) }
    private val manager by lazy { VaultKeyManager(keyDirectory, store, biometricSlot = bio) }
    private val slotFile by lazy { File(keyDirectory, VaultKeyManager.PIN_SLOT_FILE_NAME) }
    private val bioFile by lazy { File(keyDirectory, BiometricSlotManager.BIO_SLOT_FILE_NAME) }

    private suspend fun enrollBiometrics(keys: UnlockedVaultKeys) {
        val payload = keys.encodePayload()
        bio.completeEnrollment(bio.beginEnrollment(), payload)
        payload.fill(0)
    }

    private fun failure(block: suspend () -> Unit): Throwable? =
        runCatching { runBlocking { block() } }.exceptionOrNull()

    @Test
    fun checkSlotAcceptsAValidSlotWithoutPin() =
        runBlocking {
            manager.create(pin("802613")).close()
            manager.checkSlot()
        }

    @Test
    fun checkSlotDetectsUnrecoverableStates() =
        runBlocking {
            assertTrue(failure { manager.checkSlot() } is VaultKeyException.NotInitialized)
            manager.create(pin("802613")).close()
            val original = slotFile.readBytes()

            slotFile.writeBytes(original.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
            assertTrue(failure { manager.checkSlot() } is VaultKeyException.SlotCorrupted)

            slotFile.writeBytes(original.copyOf().also { it[4] = 7 })
            assertTrue(failure { manager.checkSlot() } is VaultKeyException.UnsupportedSlotVersion)

            slotFile.writeBytes(original)
            store.delete()
            assertTrue(failure { manager.checkSlot() } is VaultKeyException.KeyUnavailable)
        }

    @Test
    fun biometricPayloadOpensTheSameKeys() =
        runBlocking {
            val created = manager.create(pin("802613"))
            enrollBiometrics(created)
            val ready = bio.prepareUnlock() as BiometricSlotManager.Preparation.Ready
            val payload = bio.open(ready.cipher)
            val opened = manager.keysFromPayload(payload)
            assertArrayEquals(created.copyDatabaseKey(), opened.copyDatabaseKey())
            assertEquals(created.contentKeyset.keyIds, opened.contentKeyset.keyIds)
        }

    @Test
    fun invalidPayloadIsRejected() {
        assertTrue(failure { manager.keysFromPayload(ByteArray(10)) } is VaultKeyException.SlotCorrupted)
    }

    @Test
    fun changePinKeepsTheBiometricSlot() =
        runBlocking {
            val created = manager.create(pin("802613"))
            enrollBiometrics(created)
            val before = bioFile.readBytes()
            manager.changePin(pin("802613"), pin("591847"))
            assertArrayEquals(before, bioFile.readBytes())
            assertTrue(bioStore.hasKey)
        }

    @Test
    fun rotateContentKeyRemovesTheBiometricSlot() =
        runBlocking {
            val created = manager.create(pin("802613"))
            enrollBiometrics(created)
            manager.rotateContentKey(pin("802613")).close()
            assertFalse(bioFile.exists())
            assertFalse(bioStore.hasKey)
        }

    @Test
    fun wrongPinRotationKeepsTheBiometricSlot() =
        runBlocking {
            val created = manager.create(pin("802613"))
            enrollBiometrics(created)
            assertTrue(failure { manager.rotateContentKey(pin("000000")) } is VaultKeyException.InvalidPin)
            assertTrue(bioFile.exists())
        }

    @Test
    fun createRemovesAStaleBiometricSlot() =
        runBlocking {
            keyDirectory.mkdirs()
            bioFile.writeBytes(byteArrayOf(1, 2, 3))
            manager.create(pin("802613")).close()
            assertFalse(bioFile.exists())
            assertEquals(listOf(VaultKeyManager.PIN_SLOT_FILE_NAME), keyDirectory.list()!!.toList())
        }
}
