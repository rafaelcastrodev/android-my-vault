package dev.myvault.feature.lock

import dev.myvault.core.security.Pin
import dev.myvault.core.security.digits
import dev.myvault.core.session.BiometricSettingsGateway
import dev.myvault.core.session.BiometricUnlockPreparation
import dev.myvault.core.session.BiometricUnlockResult
import dev.myvault.core.session.CreateResult
import dev.myvault.core.session.EnrollmentStart
import dev.myvault.core.session.LockGateway
import dev.myvault.core.session.PinChangeGateway
import dev.myvault.core.session.PinChangeNotice
import dev.myvault.core.session.PinChangeResult
import dev.myvault.core.session.PinCheck
import dev.myvault.core.session.PinUnlockResult
import dev.myvault.core.session.SetupGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import javax.crypto.Cipher

fun testCipher(): Cipher = Cipher.getInstance("AES/GCM/NoPadding")

fun readyPreparation(cipher: Cipher = testCipher()) = BiometricUnlockPreparation.Ready(cipher, generation = 0)

class FakeLockGateway : LockGateway {
    override val lockEvents = MutableStateFlow(0L)
    override val pinChangeNotice = MutableStateFlow<PinChangeNotice?>(null)
    var lockoutMs = 0L
    var pinResult: PinUnlockResult = PinUnlockResult.Unlocked
    var pinGate: CompletableDeferred<Unit>? = null
    val pins = mutableListOf<String>()
    var preparation: BiometricUnlockPreparation = BiometricUnlockPreparation.NotEnabled
    var preparations = 0
    var biometricResult: BiometricUnlockResult = BiometricUnlockResult.Unlocked
    val completed = mutableListOf<BiometricUnlockPreparation.Ready>()

    fun lock() {
        lockEvents.value += 1
    }

    override suspend fun remainingPinLockoutMs(): Long = lockoutMs

    override suspend fun unlockWithPin(pin: Pin): PinUnlockResult {
        pins += pin.digits()
        pin.wipe()
        pinGate?.await()
        return pinResult
    }

    override suspend fun prepareBiometricUnlock(): BiometricUnlockPreparation {
        preparations++
        return preparation
    }

    override suspend fun completeBiometricUnlock(preparation: BiometricUnlockPreparation.Ready): BiometricUnlockResult {
        completed += preparation
        return biometricResult
    }
}

class FakeSetupGateway : SetupGateway {
    override val lockEvents = MutableStateFlow(0L)
    var createResult: CreateResult = CreateResult.Created
    var createGate: CompletableDeferred<Unit>? = null
    val createdPins = mutableListOf<String>()
    var biometricAvailable = true
    var enrollment: EnrollmentStart = EnrollmentStart.Ready(testCipher())
    var enrollmentCompletes = true
    var finished = 0
    var cancelled = 0
    val completedCiphers = mutableListOf<Cipher>()

    fun lock() {
        lockEvents.value += 1
    }

    override suspend fun createVault(pin: Pin): CreateResult {
        createdPins += pin.digits()
        pin.wipe()
        createGate?.await()
        return createResult
    }

    override suspend fun beginBiometricEnrollmentFromSession(): EnrollmentStart = enrollment

    override fun finishSetup() {
        finished++
    }

    override suspend fun isBiometricAvailable(): Boolean = biometricAvailable

    override suspend fun completeBiometricEnrollment(cipher: Cipher): Boolean {
        completedCiphers += cipher
        return enrollmentCompletes
    }

    override fun cancelBiometricEnrollment() {
        cancelled++
    }
}

class FakeBiometricSettingsGateway : BiometricSettingsGateway {
    var available = true
    var enabled = false
    val pins = mutableListOf<String>()
    var start: EnrollmentStart = EnrollmentStart.Ready(testCipher())
    var completes = true
    var cancelled = 0

    override suspend fun isBiometricEnabled(): Boolean = enabled

    override suspend fun beginBiometricEnrollmentWithPin(pin: Pin): EnrollmentStart {
        pins += pin.digits()
        pin.wipe()
        return start
    }

    override suspend fun disableBiometrics() {
        enabled = false
    }

    override suspend fun isBiometricAvailable(): Boolean = available

    override suspend fun completeBiometricEnrollment(cipher: Cipher): Boolean {
        if (completes) enabled = true
        return completes
    }

    override fun cancelBiometricEnrollment() {
        cancelled++
    }
}

class FakePinChangeGateway : PinChangeGateway {
    var current = "802613"
    var check: PinCheck = PinCheck.Verified
    var checkGate: CompletableDeferred<Unit>? = null
    var result: PinChangeResult? = null
    var changeGate: CompletableDeferred<Unit>? = null
    val checked = mutableListOf<String>()
    val changedTo = mutableListOf<String>()
    var verified = false
    var cancelled = 0

    override suspend fun verifyCurrentPin(pin: Pin): PinCheck {
        checked += pin.digits()
        pin.wipe()
        checkGate?.await()
        verified = check == PinCheck.Verified
        return check
    }

    override fun isCurrentPin(candidate: Pin): Boolean = verified && candidate.digits() == current

    override suspend fun changePin(newPin: Pin): PinChangeResult {
        val digits = newPin.digits()
        newPin.wipe()
        changeGate?.await()
        val outcome =
            result ?: when {
                !verified -> PinChangeResult.NOT_VERIFIED
                digits == current -> PinChangeResult.SAME_PIN
                else -> PinChangeResult.CHANGED
            }
        if (outcome == PinChangeResult.CHANGED) {
            changedTo += digits
            current = digits
            verified = false
        }
        return outcome
    }

    override fun cancelPinChange() {
        cancelled++
        verified = false
    }
}
