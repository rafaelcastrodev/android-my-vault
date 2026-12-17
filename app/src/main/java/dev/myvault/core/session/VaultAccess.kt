package dev.myvault.core.session

import dev.myvault.core.database.DatabaseUnavailableException
import dev.myvault.core.security.BiometricAvailability
import dev.myvault.core.security.BiometricSlotException
import dev.myvault.core.security.BiometricSlotManager
import dev.myvault.core.security.Pin
import dev.myvault.core.security.PinAttemptLimiter
import dev.myvault.core.security.UnlockedVaultKeys
import dev.myvault.core.security.VaultKeyException
import dev.myvault.core.security.VaultKeyManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.crypto.Cipher
import kotlin.coroutines.cancellation.CancellationException

/**
 * Application-scoped access control (ADR 0009): decides what the gate shows
 * (D6), creates the vault, unlocks by PIN (with [PinAttemptLimiter], D4) or
 * biometrics (D5), enrolls and removes the biometric slot, and locks (D2).
 *
 * Slow operations run in [scope] (the application scope), not in the
 * caller's: if the screen goes away mid-derivation, the attempt bookkeeping
 * still completes, and [VaultSession]'s generation discards a late unlock.
 * Every [Pin] passed in is owned and wiped here. Nothing is logged.
 */
class VaultAccess(
    private val keyManager: VaultKeyManager,
    private val biometricSlot: BiometricSlotManager,
    private val attempts: PinAttemptLimiter,
    private val session: VaultSession<*>,
    private val databaseExists: () -> Boolean,
    private val biometricAvailability: BiometricAvailability,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SessionGateway,
    LockGateway,
    SetupGateway,
    BiometricSettingsGateway {
    private enum class Presence { UNKNOWN, ABSENT, PRESENT, UNRECOVERABLE }

    private val guard = Any()
    private var presence = Presence.UNKNOWN
    private var setupOpen = false
    private var pendingPayload: ByteArray? = null

    /** Serializes presence detection and creation, so a stale detection never overwrites a creation. */
    private val presenceMutex = Mutex()

    private val mutableGate = MutableStateFlow(GateState.CHECKING)
    override val gateState: StateFlow<GateState> = mutableGate.asStateFlow()

    override val lockEvents: StateFlow<Long> get() = session.generations

    /** Re-detects slot and database. Called on start and whenever the app returns while locked. */
    fun refresh() {
        scope.launch(dispatcher) { detectPresence() }
    }

    /** Activity started: re-detect unless unlocked (files may have changed while stopped). */
    fun onForeground() {
        if (!session.isUnlocked.value) refresh()
    }

    /** Locks now (D2): keys wiped, database closed, pending enrollment dropped, setup flow left. */
    override fun lock() {
        session.lock()
        synchronized(guard) {
            setupOpen = false
            pendingPayload?.fill(0)
            pendingPayload = null
        }
        publish()
    }

    // region First access

    override suspend fun createVault(pin: Pin): CreateResult =
        detached {
            try {
                presenceMutex.withLock {
                    if (presenceSnapshot() != Presence.ABSENT) return@withLock CreateResult.Failed
                    val generation = session.currentGeneration()
                    attempts.clear()
                    val keys = keyManager.create(pin)
                    val opened = openSession(generation, keys)
                    synchronized(guard) {
                        presence = Presence.PRESENT
                        setupOpen = opened == Opened.OPENED
                    }
                    publish()
                    when (opened) {
                        Opened.OPENED -> CreateResult.Created
                        Opened.SUPERSEDED -> CreateResult.Superseded
                        Opened.FAILED -> CreateResult.Failed
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                refresh()
                CreateResult.Failed
            } finally {
                pin.wipe()
            }
        }

    override suspend fun beginBiometricEnrollmentFromSession(): EnrollmentStart =
        detached {
            val payload = session.withKeys(UnlockedVaultKeys::encodePayload) ?: return@detached EnrollmentStart.Failed
            startEnrollment(payload)
        }

    override fun finishSetup() {
        synchronized(guard) { setupOpen = false }
        publish()
    }

    // endregion

    // region Lock screen

    override suspend fun remainingPinLockoutMs(): Long = attempts.remainingLockoutMs()

    override suspend fun unlockWithPin(pin: Pin): PinUnlockResult =
        detached {
            try {
                val generation = session.currentGeneration()
                when (val outcome = attempts.attempt { keyManager.unlock(pin) }) {
                    is PinAttemptLimiter.Outcome.Throttled -> {
                        PinUnlockResult.Throttled(outcome.remainingMs)
                    }

                    is PinAttemptLimiter.Outcome.WrongPin -> {
                        PinUnlockResult.WrongPin(outcome.lockoutMs)
                    }

                    is PinAttemptLimiter.Outcome.Success -> {
                        when (openSession(generation, outcome.value)) {
                            Opened.OPENED -> PinUnlockResult.Unlocked
                            Opened.SUPERSEDED -> PinUnlockResult.Superseded
                            Opened.FAILED -> PinUnlockResult.Failed
                        }
                    }
                }
            } catch (e: VaultKeyException) {
                if (handleKeyFailure(e)) PinUnlockResult.Unrecoverable else PinUnlockResult.Failed
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                PinUnlockResult.Failed
            } finally {
                pin.wipe()
                publish()
            }
        }

    override suspend fun prepareBiometricUnlock(): BiometricUnlockPreparation =
        detached {
            val generation = session.currentGeneration()
            try {
                when (val prepared = biometricSlot.prepareUnlock()) {
                    BiometricSlotManager.Preparation.NotEnabled -> {
                        BiometricUnlockPreparation.NotEnabled
                    }

                    BiometricSlotManager.Preparation.Removed -> {
                        BiometricUnlockPreparation.Removed
                    }

                    is BiometricSlotManager.Preparation.Ready -> {
                        BiometricUnlockPreparation.Ready(
                            prepared.cipher,
                            generation,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                BiometricUnlockPreparation.Failed
            }
        }

    override suspend fun completeBiometricUnlock(preparation: BiometricUnlockPreparation.Ready): BiometricUnlockResult =
        detached {
            val payload =
                try {
                    biometricSlot.open(preparation.cipher)
                } catch (_: BiometricSlotException.Corrupted) {
                    return@detached BiometricUnlockResult.Removed
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@detached BiometricUnlockResult.Failed
                }
            try {
                val keys = keyManager.keysFromPayload(payload)
                attempts.recordSuccess()
                when (openSession(preparation.generation, keys)) {
                    Opened.OPENED -> BiometricUnlockResult.Unlocked
                    Opened.SUPERSEDED -> BiometricUnlockResult.Superseded
                    Opened.FAILED -> BiometricUnlockResult.Failed
                }
            } catch (_: VaultKeyException.SlotCorrupted) {
                biometricSlot.disable()
                BiometricUnlockResult.Removed
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                BiometricUnlockResult.Failed
            } finally {
                payload.fill(0)
                publish()
            }
        }

    // endregion

    // region Biometric settings

    override suspend fun isBiometricAvailable(): Boolean =
        withContext(dispatcher) {
            try {
                biometricAvailability.canUseStrongBiometrics()
            } catch (_: RuntimeException) {
                false
            }
        }

    override suspend fun isBiometricEnabled(): Boolean = biometricSlot.isEnabled()

    override suspend fun beginBiometricEnrollmentWithPin(pin: Pin): EnrollmentStart =
        detached {
            try {
                when (val outcome = attempts.attempt { keyManager.unlock(pin) }) {
                    is PinAttemptLimiter.Outcome.Throttled -> {
                        EnrollmentStart.Throttled(outcome.remainingMs)
                    }

                    is PinAttemptLimiter.Outcome.WrongPin -> {
                        EnrollmentStart.WrongPin(outcome.lockoutMs)
                    }

                    is PinAttemptLimiter.Outcome.Success -> {
                        val payload = outcome.value.use(UnlockedVaultKeys::encodePayload)
                        startEnrollment(payload)
                    }
                }
            } catch (e: VaultKeyException) {
                handleKeyFailure(e)
                EnrollmentStart.Failed
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                EnrollmentStart.Failed
            } finally {
                pin.wipe()
            }
        }

    override suspend fun completeBiometricEnrollment(cipher: Cipher): Boolean =
        detached {
            val payload = takePendingPayload() ?: return@detached false
            try {
                biometricSlot.completeEnrollment(cipher, payload)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            } finally {
                payload.fill(0)
            }
        }

    override fun cancelBiometricEnrollment() {
        takePendingPayload()?.fill(0)
    }

    override suspend fun disableBiometrics() {
        detached { biometricSlot.disable() }
    }

    // endregion

    private enum class Opened { OPENED, SUPERSEDED, FAILED }

    /** Opens the database for [keys] (ownership passes to the session). */
    private suspend fun openSession(
        generation: Long,
        keys: UnlockedVaultKeys,
    ): Opened =
        try {
            when (session.open(generation, keys)) {
                VaultSession.OpenResult.OPENED -> Opened.OPENED
                VaultSession.OpenResult.SUPERSEDED -> Opened.SUPERSEDED
            }
        } catch (_: DatabaseUnavailableException) {
            Opened.FAILED
        }

    /** Holds [payload] for the prompt; only while unlocked. Wiped by [lock]. */
    private suspend fun startEnrollment(payload: ByteArray): EnrollmentStart {
        if (!session.isUnlocked.value) {
            payload.fill(0)
            return EnrollmentStart.Failed
        }
        val cipher =
            try {
                biometricSlot.beginEnrollment()
            } catch (e: CancellationException) {
                payload.fill(0)
                throw e
            } catch (_: Exception) {
                payload.fill(0)
                return EnrollmentStart.Failed
            }
        synchronized(guard) {
            pendingPayload?.fill(0)
            pendingPayload = payload
        }
        return EnrollmentStart.Ready(cipher)
    }

    private fun takePendingPayload(): ByteArray? =
        synchronized(guard) {
            pendingPayload.also { pendingPayload = null }
        }

    /**
     * Unrecoverable slot states (D6) switch the gate to the blocking screen
     * and lock. Returns true for those; transient errors return false.
     */
    private fun handleKeyFailure(error: VaultKeyException): Boolean =
        when (error) {
            is VaultKeyException.SlotCorrupted,
            is VaultKeyException.UnsupportedSlotVersion,
            is VaultKeyException.KeyUnavailable,
            -> {
                synchronized(guard) { presence = Presence.UNRECOVERABLE }
                lock()
                true
            }

            is VaultKeyException.NotInitialized -> {
                refresh()
                false
            }

            else -> {
                false
            }
        }

    private suspend fun detectPresence() {
        presenceMutex.withLock {
            val detected =
                try {
                    val hasSlot = keyManager.isInitialized()
                    val hasDatabase = databaseExists()
                    when {
                        !hasSlot && !hasDatabase -> {
                            Presence.ABSENT
                        }

                        !hasSlot -> {
                            Presence.UNRECOVERABLE
                        }

                        else -> {
                            keyManager.checkSlot()
                            Presence.PRESENT
                        }
                    }
                } catch (e: VaultKeyException) {
                    when (e) {
                        is VaultKeyException.SlotCorrupted,
                        is VaultKeyException.UnsupportedSlotVersion,
                        is VaultKeyException.KeyUnavailable,
                        -> {
                            Presence.UNRECOVERABLE
                        }

                        // The slot vanished between the two checks; detect again next time.
                        is VaultKeyException.NotInitialized -> {
                            if (databaseExists()) Presence.UNRECOVERABLE else Presence.ABSENT
                        }

                        // Transient (e.g. Keystore busy): the lock screen reports failures per attempt.
                        else -> {
                            Presence.PRESENT
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Presence.PRESENT
                }
            synchronized(guard) {
                // An unrecoverable state found by an unlock attempt stays until restart.
                if (presence != Presence.UNRECOVERABLE) presence = detected
            }
            publish()
        }
    }

    private fun presenceSnapshot(): Presence = synchronized(guard) { presence }

    /**
     * Recomputes the gate. Every session change is followed by a call, and the
     * session state is read inside [guard], so the last publication always
     * reflects the latest lock.
     */
    private fun publish() {
        synchronized(guard) {
            val unlocked = session.isUnlocked.value
            mutableGate.value =
                when (presence) {
                    Presence.UNKNOWN -> {
                        GateState.CHECKING
                    }

                    Presence.UNRECOVERABLE -> {
                        GateState.UNRECOVERABLE
                    }

                    Presence.ABSENT -> {
                        GateState.FIRST_ACCESS
                    }

                    Presence.PRESENT -> {
                        when {
                            !unlocked -> GateState.LOCKED
                            setupOpen -> GateState.FIRST_ACCESS
                            else -> GateState.UNLOCKED
                        }
                    }
                }
        }
    }

    private suspend fun <T> detached(block: suspend CoroutineScope.() -> T): T =
        scope.async(dispatcher, block = block).await()
}
