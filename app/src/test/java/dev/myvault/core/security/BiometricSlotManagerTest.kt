package dev.myvault.core.security

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyStoreException

@OptIn(ExperimentalCoroutinesApi::class)
class BiometricSlotManagerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val keyStore = FakeBiometricKeyStore()
    private val directory by lazy { File(folder.root, "keys") }
    private val manager by lazy { BiometricSlotManager(directory, keyStore, UnconfinedTestDispatcher()) }
    private val slotFile by lazy { File(directory, BiometricSlotManager.BIO_SLOT_FILE_NAME) }
    private val payload = ByteArray(80) { it.toByte() }

    private suspend fun enroll() = manager.completeEnrollment(manager.beginEnrollment(), payload.copyOf())

    @Test
    fun notEnabledWithoutSlot() =
        runTest {
            assertFalse(manager.isEnabled())
            assertEquals(BiometricSlotManager.Preparation.NotEnabled, manager.prepareUnlock())
        }

    @Test
    fun enrollThenUnlockRoundTrips() =
        runTest {
            enroll()
            assertTrue(manager.isEnabled())
            val ready = manager.prepareUnlock() as BiometricSlotManager.Preparation.Ready
            assertArrayEquals(payload, manager.open(ready.cipher))
            assertEquals(listOf(BiometricSlotManager.BIO_SLOT_FILE_NAME), directory.list()!!.toList())
        }

    @Test
    fun invalidatedKeyRemovesSlotAndKey() =
        runTest {
            enroll()
            keyStore.invalidated = true
            assertEquals(BiometricSlotManager.Preparation.Removed, manager.prepareUnlock())
            assertFalse(slotFile.exists())
            assertFalse(keyStore.hasKey)
            // Shown once: afterwards biometrics are simply off.
            assertEquals(BiometricSlotManager.Preparation.NotEnabled, manager.prepareUnlock())
        }

    @Test
    fun missingKeyCountsAsInvalidated() =
        runTest {
            enroll()
            keyStore.delete()
            assertEquals(BiometricSlotManager.Preparation.Removed, manager.prepareUnlock())
            assertFalse(slotFile.exists())
        }

    @Test
    fun unreadableSlotIsRemoved() =
        runTest {
            enroll()
            slotFile.writeBytes(byteArrayOf(1, 2, 3))
            assertEquals(BiometricSlotManager.Preparation.Removed, manager.prepareUnlock())
            assertFalse(slotFile.exists())
        }

    @Test
    fun tamperedCiphertextIsRemovedOnOpen() =
        runTest {
            enroll()
            val bytes = slotFile.readBytes().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
            slotFile.writeBytes(bytes)
            val ready = manager.prepareUnlock() as BiometricSlotManager.Preparation.Ready
            val failure = runCatching { manager.open(ready.cipher) }.exceptionOrNull()
            assertTrue(failure is BiometricSlotException.Corrupted)
            assertFalse(slotFile.exists())
        }

    @Test
    fun transientKeystoreErrorKeepsTheSlot() =
        runTest {
            enroll()
            keyStore.failWith = KeyStoreException("busy")
            val failure = runCatching { manager.prepareUnlock() }.exceptionOrNull()
            assertTrue(failure is BiometricSlotException.KeystoreFailure)
            assertTrue(slotFile.exists())
        }

    @Test
    fun disableDeletesSlotAndKey() =
        runTest {
            enroll()
            manager.disable()
            assertFalse(manager.isEnabled())
            assertFalse(keyStore.hasKey)
        }

    @Test
    fun newEnrollmentReplacesSlotAndKey() =
        runTest {
            enroll()
            manager.beginEnrollment()
            assertFalse(slotFile.exists())
            assertEquals(2, keyStore.created)
        }

    @Test
    fun enrollmentFailureIsTyped() =
        runTest {
            keyStore.failWith = KeyStoreException("no biometric enrolled")
            val failure = runCatching { manager.beginEnrollment() }.exceptionOrNull()
            assertTrue(failure is BiometricSlotException.KeystoreFailure)
        }
}
