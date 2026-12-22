package dev.myvault.feature.lock

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.myvault.app.vaultContainer
import dev.myvault.core.security.Pin
import dev.myvault.core.session.BiometricUnlockPreparation
import dev.myvault.core.session.BiometricUnlockResult
import dev.myvault.core.session.LockGateway
import dev.myvault.core.session.PinChangeNotice
import dev.myvault.core.session.PinUnlockResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.crypto.Cipher

enum class LockMessage { WRONG_PIN, GENERIC_ERROR, BIOMETRIC_ERROR }

data class LockUiState(
    val filledDigits: Int = 0,
    val pinLength: Int = Pin.LENGTH,
    /** PIN derivation (~3 s) or biometric completion in progress. */
    val verifying: Boolean = false,
    val message: LockMessage? = null,
    /** Remaining PIN delay in whole seconds; 0 when the PIN can be typed. */
    val lockoutSeconds: Long = 0,
    val biometricEnabled: Boolean = false,
    /** `K_bio` was invalidated and the slot removed: shown once (D5). */
    val biometricRemoved: Boolean = false,
    /** The app locked during a PIN change (ADR 0019): which PIN is valid. */
    val pinChangeNotice: PinChangeNotice? = null,
) {
    val keypadEnabled: Boolean get() = !verifying && lockoutSeconds == 0L
}

/**
 * Lock screen (ADR 0009). Typed digits live only in a wiped [PinBuffer];
 * the UI state holds their count. Every lock event (D2) resets the screen
 * and wipes the partial entry. Biometrics are prepared when the screen is
 * resumed ([onResumed]): `K_bio` requires an unlocked device, and the lock
 * event itself happens in `onStop`, often with the screen already off.
 * Preparing also detects an invalidated `K_bio` before any prompt (D5). The
 * prompt is offered automatically once after each lock.
 */
class LockViewModel(
    private val gateway: LockGateway,
) : ViewModel() {
    private val buffer = PinBuffer()
    private val mutableUiState = MutableStateFlow(LockUiState())
    val uiState: StateFlow<LockUiState> = mutableUiState.asStateFlow()

    private val mutableBiometricPrompt = MutableStateFlow<Cipher?>(null)

    /** Cipher to show in `BiometricPrompt`; cleared by [onBiometricPromptShown]. */
    val biometricPrompt: StateFlow<Cipher?> = mutableBiometricPrompt.asStateFlow()

    private var prepared: BiometricUnlockPreparation.Ready? = null
    private var countdownJob: Job? = null
    private var prepareJob: Job? = null
    private var autoPromptPending = true

    init {
        reset()
        viewModelScope.launch { gateway.lockEvents.drop(1).collect { reset() } }
        viewModelScope.launch {
            gateway.pinChangeNotice.collect { notice -> mutableUiState.update { it.copy(pinChangeNotice = notice) } }
        }
    }

    /** The lock screen is visible and the device unlocked: prepare biometrics, prompting once per lock. */
    fun onResumed() {
        val autoPrompt = autoPromptPending
        autoPromptPending = false
        prepareBiometric(autoPrompt)
    }

    fun onDigit(digit: Int) {
        if (!uiState.value.keypadEnabled) return
        buffer.append(digit)
        mutableUiState.update { it.copy(filledDigits = buffer.count, message = null) }
        if (buffer.isComplete) submit()
    }

    fun onBackspace() {
        if (!uiState.value.keypadEnabled) return
        buffer.removeLast()
        mutableUiState.update { it.copy(filledDigits = buffer.count) }
    }

    /** Biometric button. */
    fun onBiometricRequested() {
        if (uiState.value.verifying) return
        val ready = prepared
        if (ready != null) mutableBiometricPrompt.value = ready.cipher else prepareBiometric(autoPrompt = true)
    }

    fun onBiometricPromptShown() {
        mutableBiometricPrompt.value = null
    }

    fun onBiometricSucceeded() {
        val ready = prepared ?: return
        prepared = null
        mutableUiState.update { it.copy(verifying = true, message = null) }
        viewModelScope.launch {
            val result = gateway.completeBiometricUnlock(ready)
            mutableUiState.update { it.copy(verifying = false) }
            when (result) {
                // The gate switches by itself; a superseded result needs no message.
                BiometricUnlockResult.Unlocked, BiometricUnlockResult.Superseded -> {}

                BiometricUnlockResult.Removed -> {
                    mutableUiState.update { it.copy(biometricEnabled = false, biometricRemoved = true) }
                }

                BiometricUnlockResult.Failed -> {
                    mutableUiState.update { it.copy(message = LockMessage.BIOMETRIC_ERROR) }
                    prepareBiometric(autoPrompt = false)
                }
            }
        }
    }

    /** Prompt closed without success; [isError] for errors other than user cancellation. */
    fun onBiometricDismissed(isError: Boolean) {
        if (isError) mutableUiState.update { it.copy(message = LockMessage.BIOMETRIC_ERROR) }
        // A Keystore operation is authorized once; prepare a fresh cipher for the next try.
        prepareBiometric(autoPrompt = false)
    }

    private fun submit() {
        val pin = buffer.takePin()
        mutableUiState.update { it.copy(verifying = true, message = null) }
        viewModelScope.launch {
            val result = gateway.unlockWithPin(pin)
            mutableUiState.update { it.copy(verifying = false, filledDigits = 0) }
            when (result) {
                // The gate switches by itself; a superseded result needs no message.
                PinUnlockResult.Unlocked, PinUnlockResult.Unrecoverable, PinUnlockResult.Superseded -> {}

                is PinUnlockResult.WrongPin -> {
                    mutableUiState.update { it.copy(message = LockMessage.WRONG_PIN) }
                    startCountdown(result.lockoutMs)
                }

                is PinUnlockResult.Throttled -> {
                    startCountdown(result.remainingMs)
                }

                PinUnlockResult.Failed -> {
                    mutableUiState.update { it.copy(message = LockMessage.GENERIC_ERROR) }
                }
            }
        }
    }

    private fun reset() {
        buffer.wipe()
        prepared = null
        mutableBiometricPrompt.value = null
        countdownJob?.cancel()
        mutableUiState.update {
            LockUiState(verifying = it.verifying, biometricEnabled = it.biometricEnabled)
        }
        prepareJob?.cancel()
        autoPromptPending = true
        viewModelScope.launch { startCountdown(gateway.remainingPinLockoutMs()) }
    }

    private fun prepareBiometric(autoPrompt: Boolean) {
        prepareJob?.cancel()
        prepareJob =
            viewModelScope.launch {
                when (val preparation = gateway.prepareBiometricUnlock()) {
                    is BiometricUnlockPreparation.Ready -> {
                        prepared = preparation
                        mutableUiState.update { it.copy(biometricEnabled = true) }
                        if (autoPrompt && !uiState.value.verifying) mutableBiometricPrompt.value = preparation.cipher
                    }

                    BiometricUnlockPreparation.Removed -> {
                        prepared = null
                        mutableUiState.update { it.copy(biometricEnabled = false, biometricRemoved = true) }
                    }

                    BiometricUnlockPreparation.NotEnabled, BiometricUnlockPreparation.Failed -> {
                        prepared = null
                        mutableUiState.update { it.copy(biometricEnabled = false) }
                    }
                }
            }
    }

    private fun startCountdown(durationMs: Long) {
        countdownJob?.cancel()
        if (durationMs <= 0) {
            mutableUiState.update { it.copy(lockoutSeconds = 0) }
            return
        }
        buffer.wipe()
        countdownJob =
            viewModelScope.launch {
                lockoutCountdown(durationMs).collect { seconds ->
                    mutableUiState.update { it.copy(lockoutSeconds = seconds, filledDigits = buffer.count) }
                }
            }
    }

    override fun onCleared() {
        buffer.wipe()
    }

    companion object {
        val Factory =
            viewModelFactory {
                initializer { LockViewModel(vaultContainer().vaultAccess) }
            }
    }
}
