package dev.myvault.core.security

import com.google.crypto.tink.InsecureSecretKeyAccess
import com.google.crypto.tink.TinkProtoKeysetFormat
import com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKey
import com.google.crypto.tink.streamingaead.StreamingAeadConfig2026
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.storage.ObjectNameGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStoreException

class VaultKeyManagerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val store = FakeSlotKeyStore()
    private val keyDirectory by lazy { File(folder.root, "vault/keys") }
    private val manager by lazy { VaultKeyManager(keyDirectory, store) }
    private val slotFile by lazy { File(keyDirectory, VaultKeyManager.PIN_SLOT_FILE_NAME) }
    private val names = ObjectNameGenerator()

    private inline fun <reified T : VaultKeyException> assertFails(block: () -> Unit): T {
        try {
            block()
        } catch (e: VaultKeyException) {
            if (e is T) return e
            fail("expected ${T::class.simpleName}, got ${e::class.simpleName}")
        }
        fail("expected ${T::class.simpleName}, nothing thrown")
        throw AssertionError()
    }

    private fun UnlockedVaultKeys.encrypt(
        plaintext: ByteArray,
        name: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        objectCipher.newEncryptingStream(out, ObjectKind.CONTENT, name).use { it.write(plaintext) }
        return out.toByteArray()
    }

    private fun UnlockedVaultKeys.decrypt(
        ciphertext: ByteArray,
        name: String,
    ): ByteArray =
        objectCipher.newDecryptingStream(ByteArrayInputStream(ciphertext), ObjectKind.CONTENT, name).use {
            it.readBytes()
        }

    @Test
    fun createThenUnlockYieldsSameKeys() =
        runBlocking<Unit> {
            assertFalse(manager.isInitialized())
            val created = manager.create(pin("802613"))
            assertTrue(manager.isInitialized())
            val name = names.next()
            val ciphertext = created.encrypt("conteúdo".toByteArray(), name)

            val unlocked = manager.unlock(pin("802613"))
            assertArrayEquals(created.copyDatabaseKey(), unlocked.copyDatabaseKey())
            assertEquals(created.contentKeyset.keyIds, unlocked.contentKeyset.keyIds)
            assertArrayEquals("conteúdo".toByteArray(), unlocked.decrypt(ciphertext, name))
            assertEquals(32, unlocked.copyDatabaseKey().size)
            assertEquals(listOf(VaultKeyManager.PIN_SLOT_FILE_NAME), keyDirectory.list()!!.toList())
        }

    @Test
    fun databaseKeyIsIndependentRandomPerVault() =
        runBlocking<Unit> {
            val first = manager.create(pin("111111")).copyDatabaseKey()
            val other =
                VaultKeyManager(
                    File(folder.root, "other"),
                    FakeSlotKeyStore(),
                ).create(pin("111111")).copyDatabaseKey()
            assertNotEquals(first.toList(), other.toList())
            assertFalse(first.all { it == 0.toByte() })
        }

    @Test
    fun secondCreateIsRefused() =
        runBlocking<Unit> {
            manager.create(pin("123123"))
            val before = slotFile.readBytes()
            assertFails<VaultKeyException.AlreadyInitialized> { runBlocking { manager.create(pin("456456")) } }
            assertArrayEquals(before, slotFile.readBytes())
            assertEquals(1, store.created)
        }

    @Test
    fun unlockBeforeCreateIsNotInitialized() {
        assertFails<VaultKeyException.NotInitialized> { runBlocking { manager.unlock(pin("123456")) } }
    }

    @Test
    fun wrongPinDoesNotUnlock() =
        runBlocking<Unit> {
            manager.create(pin("802613"))
            assertFails<VaultKeyException.InvalidPin> { runBlocking { manager.unlock(pin("802612")) } }
        }

    @Test
    fun changePinReSealsSamePayload() =
        runBlocking<Unit> {
            val created = manager.create(pin("802613"))
            val name = names.next()
            val ciphertext = created.encrypt(byteArrayOf(1, 2, 3), name)
            val before = slotFile.readBytes()

            manager.changePin(pin("802613"), pin("135790"))

            val after = slotFile.readBytes()
            assertNotEquals(before.copyOfRange(10, 26).toList(), after.copyOfRange(10, 26).toList())
            assertFails<VaultKeyException.InvalidPin> { runBlocking { manager.unlock(pin("802613")) } }
            val unlocked = manager.unlock(pin("135790"))
            assertArrayEquals(created.copyDatabaseKey(), unlocked.copyDatabaseKey())
            assertArrayEquals(byteArrayOf(1, 2, 3), unlocked.decrypt(ciphertext, name))
            assertEquals(listOf(VaultKeyManager.PIN_SLOT_FILE_NAME), keyDirectory.list()!!.toList())
            assertEquals(1, store.created)
        }

    @Test
    fun changePinWithWrongCurrentPinLeavesSlotUntouched() =
        runBlocking<Unit> {
            manager.create(pin("802613"))
            val before = slotFile.readBytes()
            assertFails<VaultKeyException.InvalidPin> {
                runBlocking<Unit> {
                    manager.changePin(
                        pin("000000"),
                        pin("135790"),
                    )
                }
            }
            assertArrayEquals(before, slotFile.readBytes())
        }

    @Test
    fun rotationAddsPrimaryAndKeepsOldObjectsReadable() =
        runBlocking<Unit> {
            val created = manager.create(pin("802613"))
            val oldName = names.next()
            val oldObject = created.encrypt(byteArrayOf(9, 9), oldName)

            val rotated = manager.rotateContentKey(pin("802613"))
            assertNotEquals(created.contentKeyset.primaryKeyId, rotated.contentKeyset.primaryKeyId)
            assertArrayEquals(created.copyDatabaseKey(), rotated.copyDatabaseKey())

            val unlocked = manager.unlock(pin("802613"))
            assertEquals(rotated.contentKeyset.keyIds, unlocked.contentKeyset.keyIds)
            assertEquals(rotated.contentKeyset.primaryKeyId, unlocked.contentKeyset.primaryKeyId)
            assertArrayEquals(byteArrayOf(9, 9), unlocked.decrypt(oldObject, oldName))
        }

    @Test
    fun missingKeystoreKeyIsPermanentKeyUnavailable() =
        runBlocking<Unit> {
            manager.create(pin("802613"))
            store.delete()
            assertFails<VaultKeyException.KeyUnavailable> { runBlocking { manager.unlock(pin("802613")) } }
        }

    @Test
    fun keystoreErrorsAreTyped() =
        runBlocking<Unit> {
            manager.create(pin("802613"))
            store.failWith = KeyStoreException("detail that must not leak")
            val error = assertFails<VaultKeyException.KeystoreFailure> { runBlocking { manager.unlock(pin("802613")) } }
            assertEquals("Protection key operation failed", error.message)
            // Coroutine stack-trace recovery may chain a copy of the same exception; never the provider error.
            generateSequence<Throwable>(error) { it.cause }.forEach { link ->
                assertTrue(link is VaultKeyException)
                assertFalse(link.message.orEmpty().contains("detail"))
            }
        }

    @Test
    fun corruptedSlotIsReported() =
        runBlocking<Unit> {
            manager.create(pin("802613"))
            val bytes = slotFile.readBytes()
            slotFile.writeBytes(bytes.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
            assertFails<VaultKeyException.SlotCorrupted> { runBlocking { manager.unlock(pin("802613")) } }
        }

    @Test
    fun leftoverTemporaryAndKeyAreReplacedOnCreate() =
        runBlocking<Unit> {
            keyDirectory.mkdirs()
            File(keyDirectory, VaultKeyManager.PIN_SLOT_FILE_NAME + ".tmp").writeText("partial")
            store.create()
            manager.create(pin("802613"))
            assertEquals(listOf(VaultKeyManager.PIN_SLOT_FILE_NAME), keyDirectory.list()!!.toList())
            assertEquals(2, store.created)
            manager.unlock(pin("802613")).close()
        }

    @Test
    fun slotFileHoldsNoKeyMaterialOrPin() =
        runBlocking<Unit> {
            val keys = manager.create(pin("802613"))
            val file = slotFile.readBytes()
            val databaseKey = keys.copyDatabaseKey()
            val serialized = keys.contentKeyset.serialize()
            val configuration = StreamingAeadConfig2026.get()
            val handle = TinkProtoKeysetFormat.parseKeyset(serialized, InsecureSecretKeyAccess.get(), configuration)
            val keyMaterial =
                (
                    handle
                        .getAt(
                            0,
                        ).key as AesGcmHkdfStreamingKey
                ).initialKeyMaterial.toByteArray(InsecureSecretKeyAccess.get())
            assertFalse(file.containsSequence(databaseKey))
            assertFalse(file.containsSequence(keyMaterial))
            assertFalse(file.containsSequence(serialized.copyOfRange(0, 24)))
            assertFalse(file.containsSequence("802613".toByteArray()))
        }

    @Test
    fun closeWipesDatabaseKeyAndDropsKeyset() =
        runBlocking<Unit> {
            val keys = manager.create(pin("802613"))
            val field = UnlockedVaultKeys::class.java.getDeclaredField("databaseKey").apply { isAccessible = true }
            val held = field.get(keys) as ByteArray
            assertFalse(held.all { it == 0.toByte() })
            keys.close()
            assertTrue(keys.isClosed)
            assertTrue(held.all { it == 0.toByte() })
            assertTrue(runCatching { keys.copyDatabaseKey() }.exceptionOrNull() is IllegalStateException)
            assertTrue(runCatching { keys.objectCipher }.exceptionOrNull() is IllegalStateException)
            assertEquals("UnlockedVaultKeys(closed=true)", keys.toString())
        }

    @Test
    fun errorMessagesAreGeneric() {
        val messages =
            listOf(
                VaultKeyException.InvalidPin(),
                VaultKeyException.SlotCorrupted(),
                VaultKeyException.KeyUnavailable(),
                VaultKeyException.NotInitialized(),
            ).map { it.message!! }
        messages.forEach { assertFalse(it, it.contains('/') || it.any(Char::isDigit)) }
    }
}
