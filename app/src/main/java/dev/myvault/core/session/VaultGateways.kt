package dev.myvault.core.session

import dev.myvault.core.security.Pin
import kotlinx.coroutines.flow.StateFlow
import javax.crypto.Cipher

/** What the root of the UI shows (ADR 0006 as amended by ADR 0009). */
enum class GateState {
    /** Detecting slot and database on start. */
    CHECKING,

    /** No slot and no database (D6), or the setup flow after creation (biometric offer). */
    FIRST_ACCESS,
    LOCKED,
    UNLOCKED,

    /** Slot corrupted, unsupported or without `K_pin`, or database without slot (D6). */
    UNRECOVERABLE,

    /**
     * The PIN or fingerprint opened the slot, but the database file is damaged (not a database
     * or malformed; ADR 0020, D5). Blocking, with its own message and no destructive action.
     */
    DATABASE_UNREADABLE,
}

sealed interface PinUnlockResult {
    data object Unlocked : PinUnlockResult

    /** Wrong PIN; [lockoutMs] is the delay now in force (0 if none). */
    data class WrongPin(
        val lockoutMs: Long,
    ) : PinUnlockResult

    data class Throttled(
        val remainingMs: Long,
    ) : PinUnlockResult

    data object Unrecoverable : PinUnlockResult

    /** Transient or unexpected failure; generic message. */
    data object Failed : PinUnlockResult

    /** The app was locked while the unlock ran; the result was discarded. */
    data object Superseded : PinUnlockResult
}

sealed interface BiometricUnlockPreparation {
    data object NotEnabled : BiometricUnlockPreparation

    /** Show `BiometricPrompt` with [cipher] in a `CryptoObject`, then complete with this object. */
    class Ready internal constructor(
        val cipher: Cipher,
        internal val generation: Long,
    ) : BiometricUnlockPreparation

    /** `K_bio` invalidated (or slot unreadable): slot removed, PIN only. Warn once. */
    data object Removed : BiometricUnlockPreparation

    data object Failed : BiometricUnlockPreparation
}

sealed interface BiometricUnlockResult {
    data object Unlocked : BiometricUnlockResult

    data object Removed : BiometricUnlockResult

    data object Failed : BiometricUnlockResult

    data object Superseded : BiometricUnlockResult
}

sealed interface CreateResult {
    /** Vault created and unlocked; the setup flow continues with the biometric offer. */
    data object Created : CreateResult

    /** Created, but the app was locked meanwhile: the lock screen follows. */
    data object Superseded : CreateResult

    data object Failed : CreateResult
}

sealed interface EnrollmentStart {
    /** Show `BiometricPrompt` with [cipher], then call `completeBiometricEnrollment`. */
    class Ready(
        val cipher: Cipher,
    ) : EnrollmentStart

    data class WrongPin(
        val lockoutMs: Long,
    ) : EnrollmentStart

    data class Throttled(
        val remainingMs: Long,
    ) : EnrollmentStart

    data object Failed : EnrollmentStart
}

/** Current PIN check before a PIN change (ADR 0019, D3). */
sealed interface PinCheck {
    /** Correct; the current PIN is kept in memory until the change, cancel or lock. */
    data object Verified : PinCheck

    data class WrongPin(
        val lockoutMs: Long,
    ) : PinCheck

    data class Throttled(
        val remainingMs: Long,
    ) : PinCheck

    data object Failed : PinCheck
}

enum class PinChangeResult {
    CHANGED,

    /** The new PIN equals the current one; nothing was written. */
    SAME_PIN,

    /** No verified current PIN (never checked, cancelled or locked meanwhile). */
    NOT_VERIFIED,
    FAILED,
}

/**
 * Shown on the lock screen when the app locked while a PIN change ran
 * (ADR 0019): tells which PIN is valid. In memory only; cleared by the next
 * successful unlock.
 */
enum class PinChangeNotice { IN_PROGRESS, COMPLETED, NOT_COMPLETED }

/** Root gate (app/VaultSessionViewModel). */
interface SessionGateway {
    val gateState: StateFlow<GateState>

    /** Changes at every lock. */
    val lockEvents: StateFlow<Long>

    fun lock()
}

/** Lock screen operations (feature/lock). */
interface LockGateway {
    /** Changes at every lock; the lock screen resets on each change. */
    val lockEvents: StateFlow<Long>

    /** Outcome of a PIN change interrupted by a lock, or `null`. */
    val pinChangeNotice: StateFlow<PinChangeNotice?>

    suspend fun remainingPinLockoutMs(): Long

    /** Takes ownership of [pin] and wipes it. */
    suspend fun unlockWithPin(pin: Pin): PinUnlockResult

    suspend fun prepareBiometricUnlock(): BiometricUnlockPreparation

    suspend fun completeBiometricUnlock(preparation: BiometricUnlockPreparation.Ready): BiometricUnlockResult
}

/** Biometric enrollment shared by first access and settings. */
interface BiometricEnrollmentGateway {
    suspend fun isBiometricAvailable(): Boolean

    suspend fun completeBiometricEnrollment(cipher: Cipher): Boolean

    /** Drops the pending payload (prompt cancelled or failed). */
    fun cancelBiometricEnrollment()
}

/** First access operations (feature/setup). */
interface SetupGateway : BiometricEnrollmentGateway {
    val lockEvents: StateFlow<Long>

    /** Takes ownership of [pin] and wipes it. */
    suspend fun createVault(pin: Pin): CreateResult

    /** Biometric offer of the first access: only the fingerprint, no PIN again (D5). */
    suspend fun beginBiometricEnrollmentFromSession(): EnrollmentStart

    /** Leaves the setup flow for the unlocked area. */
    fun finishSetup()
}

/** Biometric toggle in settings (feature/settings). */
interface BiometricSettingsGateway : BiometricEnrollmentGateway {
    suspend fun isBiometricEnabled(): Boolean

    /** Enabling from settings: current PIN, then the fingerprint (D5). Takes ownership of [pin]. */
    suspend fun beginBiometricEnrollmentWithPin(pin: Pin): EnrollmentStart

    /** No PIN needed (D5). */
    suspend fun disableBiometrics()
}

/** PIN change in settings (ADR 0019, D3). */
interface PinChangeGateway {
    /** Counted by the attempt limiter. Takes ownership of [pin] and wipes it. */
    suspend fun verifyCurrentPin(pin: Pin): PinCheck

    /** Whether [candidate] equals the verified current PIN (constant time). Does not wipe it. */
    fun isCurrentPin(candidate: Pin): Boolean

    /**
     * Re-seals the slot under [newPin] (~6 s, two PBKDF2 runs) in the
     * application scope; finishes even if the app locks. The biometric slot
     * is kept. Takes ownership of [newPin] and wipes it.
     */
    suspend fun changePin(newPin: Pin): PinChangeResult

    /** Drops the verified current PIN. */
    fun cancelPinChange()
}
