package dev.myvault.core.session

import dev.myvault.core.security.BiometricSlotManager
import dev.myvault.core.security.FakeBiometricKeyStore
import dev.myvault.core.security.FakeBootClock
import dev.myvault.core.security.FakeSlotKeyStore
import dev.myvault.core.security.PinAttemptLimiter
import dev.myvault.core.security.VaultKeyException
import dev.myvault.core.security.VaultKeyManager
import dev.myvault.core.security.pin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.coroutines.CoroutineContext

/** PIN change through [VaultAccess] with the real key manager and JCA fakes (ADR 0019, D3). */
@OptIn(ExperimentalCoroutinesApi::class)
class VaultAccessPinChangeTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val slotStore = FakeSlotKeyStore()
    private val clock = FakeBootClock()
    private lateinit var keyManager: VaultKeyManager
    private lateinit var session: VaultSession<VaultSessionTest.FakeHandle>
    private val keyDirectory by lazy { File(folder.root, "vault/keys") }

    /** Holds the key manager's work until [drain], so a test can lock while a change is running. */
    private class GatedDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            synchronized(queue) { queue.addLast(block) }
        }

        fun drain() {
            while (true) {
                val next = synchronized(queue) { queue.removeFirstOrNull() } ?: return
                next.run()
            }
        }
    }

    private var gate: GatedDispatcher? = null

    private fun <T> TestScope.settle(deferred: Deferred<T>): T {
        while (!deferred.isCompleted) {
            runCurrent()
            gate?.drain()
        }
        return deferred.getCompleted()
    }

    private fun TestScope.unlockedAccess(gated: Boolean = false): VaultAccess {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        gate = if (gated) GatedDispatcher() else null
        val bio = BiometricSlotManager(keyDirectory, FakeBiometricKeyStore(), dispatcher)
        keyManager = VaultKeyManager(keyDirectory, slotStore, dispatcher = gate ?: dispatcher, biometricSlot = bio)
        val limiter = PinAttemptLimiter(File(keyDirectory, PinAttemptLimiter.FILE_NAME), clock, dispatcher)
        var exists = false
        session =
            VaultSession(
                openDatabase = {
                    exists = true
                    VaultSessionTest.FakeHandle()
                },
                closeScope = backgroundScope,
                closeDispatcher = dispatcher,
            )
        val access =
            VaultAccess(keyManager, bio, limiter, session, { exists }, { false }, backgroundScope, dispatcher)
        access.refresh()
        assertEquals(CreateResult.Created, settle(async { access.createVault(pin(OLD)) }))
        access.finishSetup()
        return access
    }

    private fun TestScope.opens(digits: String): Boolean {
        val result = settle(async { runCatching { keyManager.unlock(pin(digits)).close() } })
        val error = result.exceptionOrNull() ?: return true
        if (error is VaultKeyException.InvalidPin) return false
        throw error
    }

    @Test
    fun changesThePinOldFailsNewWorks() =
        runTest {
            val access = unlockedAccess()
            assertEquals(PinCheck.Verified, access.verifyCurrentPin(pin(OLD)))
            assertTrue(access.isCurrentPin(pin(OLD)))
            assertFalse(access.isCurrentPin(pin(NEW)))
            assertEquals(PinChangeResult.CHANGED, access.changePin(pin(NEW)))
            assertFalse(opens(OLD))
            assertTrue(opens(NEW))
            assertEquals(GateState.UNLOCKED, access.gateState.value)
            assertNull(access.pinChangeNotice.value)
        }

    @Test
    fun wrongCurrentPinIsCountedByTheLimiter() =
        runTest {
            val access = unlockedAccess()
            repeat(4) { assertEquals(PinCheck.WrongPin(0), access.verifyCurrentPin(pin(NEW))) }
            assertEquals(PinCheck.WrongPin(30_000), access.verifyCurrentPin(pin(NEW)))
            assertEquals(PinCheck.Throttled(30_000), access.verifyCurrentPin(pin(OLD)))
            assertEquals(PinChangeResult.NOT_VERIFIED, access.changePin(pin(NEW)))
            assertTrue(opens(OLD))
        }

    @Test
    fun samePinIsRefusedAndNothingIsWritten() =
        runTest {
            val access = unlockedAccess()
            access.verifyCurrentPin(pin(OLD))
            val slot = File(keyDirectory, VaultKeyManager.PIN_SLOT_FILE_NAME).readBytes()
            assertEquals(PinChangeResult.SAME_PIN, access.changePin(pin(OLD)))
            assertTrue(slot.contentEquals(File(keyDirectory, VaultKeyManager.PIN_SLOT_FILE_NAME).readBytes()))
            // The verified PIN is kept: another new PIN can still be chosen.
            assertEquals(PinChangeResult.CHANGED, access.changePin(pin(NEW)))
        }

    @Test
    fun withoutVerificationNothingChanges() =
        runTest {
            val access = unlockedAccess()
            assertEquals(PinChangeResult.NOT_VERIFIED, access.changePin(pin(NEW)))
            access.verifyCurrentPin(pin(OLD))
            access.cancelPinChange()
            assertEquals(PinChangeResult.NOT_VERIFIED, access.changePin(pin(NEW)))
            assertTrue(opens(OLD))
        }

    @Test
    fun lockWipesTheVerifiedPin() =
        runTest {
            val access = unlockedAccess()
            access.verifyCurrentPin(pin(OLD))
            access.lock()
            assertFalse(access.isCurrentPin(pin(OLD)))
            assertEquals(PinChangeResult.NOT_VERIFIED, access.changePin(pin(NEW)))
            assertNull(access.pinChangeNotice.value)
        }

    @Test
    fun lockDuringTheChangeFinishesItAndTellsTheLockScreen() =
        runTest {
            val access = unlockedAccess(gated = true)
            assertEquals(PinCheck.Verified, settle(async { access.verifyCurrentPin(pin(OLD)) }))

            val change = async { access.changePin(pin(NEW)) }
            runCurrent()
            access.lock()
            assertEquals(PinChangeNotice.IN_PROGRESS, access.pinChangeNotice.value)
            assertEquals(PinChangeResult.CHANGED, settle(change))
            assertEquals(PinChangeNotice.COMPLETED, access.pinChangeNotice.value)
            assertEquals(GateState.LOCKED, access.gateState.value)

            // The new PIN unlocks and the notice goes away.
            assertEquals(PinUnlockResult.Unlocked, settle(async { access.unlockWithPin(pin(NEW)) }))
            assertNull(access.pinChangeNotice.value)
        }

    @Test
    fun failedChangeDuringALockSaysTheOldPinStays() =
        runTest {
            val access = unlockedAccess(gated = true)
            assertEquals(PinCheck.Verified, settle(async { access.verifyCurrentPin(pin(OLD)) }))
            val change = async { access.changePin(pin(NEW)) }
            runCurrent()
            access.lock()
            // The slot file disappears under the change: it fails without touching anything else.
            File(keyDirectory, VaultKeyManager.PIN_SLOT_FILE_NAME).delete()
            assertEquals(PinChangeResult.FAILED, settle(change))
            assertEquals(PinChangeNotice.NOT_COMPLETED, access.pinChangeNotice.value)
        }

    private companion object {
        const val OLD = "802613"
        const val NEW = "591847"
    }
}
