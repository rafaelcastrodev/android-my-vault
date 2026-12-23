package dev.myvault.core.session

import dev.myvault.core.database.DatabaseUnavailableException
import dev.myvault.core.security.BiometricSlotManager
import dev.myvault.core.security.FakeBiometricKeyStore
import dev.myvault.core.security.FakeBootClock
import dev.myvault.core.security.FakeSlotKeyStore
import dev.myvault.core.security.PinAttemptLimiter
import dev.myvault.core.security.VaultKeyManager
import dev.myvault.core.security.digits
import dev.myvault.core.security.pin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Gate states (D6), PIN and biometric unlock through the real key manager with JCA fakes. */
@OptIn(ExperimentalCoroutinesApi::class)
class VaultAccessTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val slotStore = FakeSlotKeyStore()
    private val bioStore = FakeBiometricKeyStore()
    private val clock = FakeBootClock()
    private var databaseExists = false
    private var biometricAvailable = true
    private var openGate: CompletableDeferred<Unit>? = null
    private var openEntered: CompletableDeferred<Unit>? = null
    private var openFailure: Exception? = null
    private lateinit var session: VaultSession<VaultSessionTest.FakeHandle>
    private val keyDirectory by lazy { File(folder.root, "vault/keys") }

    private fun TestScope.access(): VaultAccess {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val bio = BiometricSlotManager(keyDirectory, bioStore, dispatcher)
        val keyManager = VaultKeyManager(keyDirectory, slotStore, dispatcher = dispatcher, biometricSlot = bio)
        val limiter = PinAttemptLimiter(File(keyDirectory, PinAttemptLimiter.FILE_NAME), clock, dispatcher)
        session =
            VaultSession(
                openDatabase = {
                    openEntered?.complete(Unit)
                    openGate?.await()
                    openFailure?.let { throw it }
                    databaseExists = true
                    VaultSessionTest.FakeHandle()
                },
                closeScope = backgroundScope,
                closeDispatcher = dispatcher,
            )
        return VaultAccess(
            keyManager = keyManager,
            biometricSlot = bio,
            attempts = limiter,
            session = session,
            databaseExists = { databaseExists },
            biometricAvailability = { biometricAvailable },
            scope = backgroundScope,
            dispatcher = dispatcher,
        ).also { it.refresh() }
    }

    private suspend fun VaultAccess.createAndFinish(digits: String = "802613") {
        assertEquals(CreateResult.Created, createVault(pin(digits)))
        finishSetup()
    }

    @Test
    fun firstAccessCreatesThenOffersBiometricsThenUnlocks() =
        runTest {
            val access = access()
            assertEquals(GateState.FIRST_ACCESS, access.gateState.value)

            assertEquals(CreateResult.Created, access.createVault(pin("802613")))
            // The setup flow continues (biometric offer) with the session already unlocked.
            assertEquals(GateState.FIRST_ACCESS, access.gateState.value)
            assertTrue(session.isUnlocked.value)
            assertTrue(databaseExists)

            access.finishSetup()
            assertEquals(GateState.UNLOCKED, access.gateState.value)
            access.lock()
            assertEquals(GateState.LOCKED, access.gateState.value)
            assertFalse(session.isUnlocked.value)
        }

    @Test
    fun wrongPinDoesNotUnlockAndRightPinOpensTheDatabase() =
        runTest {
            val access = access()
            access.createAndFinish()
            access.lock()

            assertEquals(PinUnlockResult.WrongPin(0), access.unlockWithPin(pin("802614")))
            assertEquals(GateState.LOCKED, access.gateState.value)
            assertFalse(session.isUnlocked.value)

            assertEquals(PinUnlockResult.Unlocked, access.unlockWithPin(pin("802613")))
            assertEquals(GateState.UNLOCKED, access.gateState.value)
            assertTrue(session.databaseOrNull() != null)
        }

    @Test
    fun fifthWrongPinStartsTheDelayAndBiometricsStillWork() =
        runTest {
            val access = access()
            assertEquals(CreateResult.Created, access.createVault(pin("802613")))
            val start = access.beginBiometricEnrollmentFromSession() as EnrollmentStart.Ready
            assertTrue(access.completeBiometricEnrollment(start.cipher))
            access.finishSetup()
            access.lock()

            repeat(4) { assertEquals(PinUnlockResult.WrongPin(0), access.unlockWithPin(pin("000000"))) }
            assertEquals(PinUnlockResult.WrongPin(30_000), access.unlockWithPin(pin("000000")))
            assertEquals(PinUnlockResult.Throttled(30_000), access.unlockWithPin(pin("802613")))

            val ready = access.prepareBiometricUnlock() as BiometricUnlockPreparation.Ready
            assertEquals(BiometricUnlockResult.Unlocked, access.completeBiometricUnlock(ready))
            assertEquals(GateState.UNLOCKED, access.gateState.value)
            assertEquals(0L, access.remainingPinLockoutMs())
        }

    @Test
    fun unreadableDatabaseWithTheRightPinBlocksWithItsOwnState() =
        runTest {
            val access = access()
            access.createAndFinish()
            access.lock()

            // A transient failure keeps the lock screen.
            openFailure = DatabaseUnavailableException(unreadable = false)
            assertEquals(PinUnlockResult.Failed, access.unlockWithPin(pin("802613")))
            assertEquals(GateState.LOCKED, access.gateState.value)

            // ADR 0020, D5: a damaged file with the right key is blocking and stays so.
            openFailure = DatabaseUnavailableException(unreadable = true)
            assertEquals(PinUnlockResult.Unrecoverable, access.unlockWithPin(pin("802613")))
            assertEquals(GateState.DATABASE_UNREADABLE, access.gateState.value)
            assertFalse(session.isUnlocked.value)
            access.refresh()
            assertEquals(GateState.DATABASE_UNREADABLE, access.gateState.value)
            assertTrue("nothing is deleted", databaseExists)
        }

    @Test
    fun databaseWithoutSlotIsUnrecoverable() =
        runTest {
            databaseExists = true
            val access = access()
            assertEquals(GateState.UNRECOVERABLE, access.gateState.value)
        }

    @Test
    fun corruptedSlotIsUnrecoverableBeforeAnyPin() =
        runTest {
            access().createAndFinish()
            val slot = File(keyDirectory, VaultKeyManager.PIN_SLOT_FILE_NAME)
            slot.writeBytes(slot.readBytes().also { it[40] = (it[40] + 1).toByte() })
            assertEquals(GateState.UNRECOVERABLE, access().gateState.value)
        }

    @Test
    fun missingKeystoreKeyIsUnrecoverable() =
        runTest {
            access().createAndFinish()
            slotStore.delete()
            assertEquals(GateState.UNRECOVERABLE, access().gateState.value)
        }

    @Test
    fun unsupportedSlotVersionIsUnrecoverable() =
        runTest {
            access().createAndFinish()
            val slot = File(keyDirectory, VaultKeyManager.PIN_SLOT_FILE_NAME)
            slot.writeBytes(slot.readBytes().also { it[4] = 9 })
            assertEquals(GateState.UNRECOVERABLE, access().gateState.value)
        }

    @Test
    fun existingVaultStartsLocked() =
        runTest {
            access().createAndFinish()
            assertEquals(GateState.LOCKED, access().gateState.value)
        }

    @Test
    fun pinIsWipedAfterUse() =
        runTest {
            val access = access()
            val created = pin("802613")
            access.createVault(created)
            assertTrue(runCatching { created.digits() }.exceptionOrNull() is IllegalStateException)
            access.lock()
            val attempt = pin("111111")
            access.unlockWithPin(attempt)
            assertTrue(runCatching { attempt.digits() }.exceptionOrNull() is IllegalStateException)
        }

    @Test
    fun lockDuringUnlockDiscardsIt() =
        runTest {
            val access = access()
            access.createAndFinish()
            access.lock()
            openGate = CompletableDeferred()
            openEntered = CompletableDeferred()

            val result = async(UnconfinedTestDispatcher(testScheduler)) { access.unlockWithPin(pin("802613")) }
            openEntered!!.await()
            // The app goes to the background while the database is being opened.
            access.lock()
            openGate!!.complete(Unit)

            assertEquals(PinUnlockResult.Superseded, result.await())
            assertEquals(GateState.LOCKED, access.gateState.value)
            assertFalse(session.isUnlocked.value)
            // The PIN was right: the counter is not left incremented.
            assertEquals(0L, access.remainingPinLockoutMs())
        }

    @Test
    fun invalidatedBiometricKeyRemovesTheSlot() =
        runTest {
            val access = access()
            access.createVault(pin("802613"))
            val start = access.beginBiometricEnrollmentFromSession() as EnrollmentStart.Ready
            assertTrue(access.completeBiometricEnrollment(start.cipher))
            access.finishSetup()
            access.lock()

            bioStore.invalidated = true
            assertEquals(BiometricUnlockPreparation.Removed, access.prepareBiometricUnlock())
            assertFalse(access.isBiometricEnabled())
            assertEquals(BiometricUnlockPreparation.NotEnabled, access.prepareBiometricUnlock())
            assertEquals(PinUnlockResult.Unlocked, access.unlockWithPin(pin("802613")))
        }

    @Test
    fun lockDropsThePendingEnrollment() =
        runTest {
            val access = access()
            access.createVault(pin("802613"))
            val start = access.beginBiometricEnrollmentFromSession() as EnrollmentStart.Ready
            access.lock()
            assertFalse(access.completeBiometricEnrollment(start.cipher))
            assertFalse(access.isBiometricEnabled())
        }

    @Test
    fun settingsEnrollmentNeedsTheCurrentPin() =
        runTest {
            val access = access()
            access.createAndFinish()
            assertEquals(EnrollmentStart.WrongPin(0), access.beginBiometricEnrollmentWithPin(pin("111111")))
            val start = access.beginBiometricEnrollmentWithPin(pin("802613")) as EnrollmentStart.Ready
            assertTrue(access.completeBiometricEnrollment(start.cipher))
            assertTrue(access.isBiometricEnabled())

            access.disableBiometrics()
            assertFalse(access.isBiometricEnabled())
            assertFalse(bioStore.hasKey)
        }

    @Test
    fun enrollmentIsRefusedWhileLocked() =
        runTest {
            val access = access()
            access.createAndFinish()
            access.lock()
            assertEquals(EnrollmentStart.Failed, access.beginBiometricEnrollmentFromSession())
            assertEquals(EnrollmentStart.Failed, access.beginBiometricEnrollmentWithPin(pin("802613")))
        }

    @Test
    fun biometricAvailabilityComesFromThePlatformCheck() =
        runTest {
            val access = access()
            assertTrue(access.isBiometricAvailable())
            biometricAvailable = false
            assertFalse(access.isBiometricAvailable())
        }
}
