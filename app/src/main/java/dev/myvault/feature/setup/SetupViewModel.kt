package dev.myvault.feature.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.myvault.app.vaultContainer
import dev.myvault.core.security.Pin
import dev.myvault.core.session.CreateResult
import dev.myvault.core.session.EnrollmentStart
import dev.myvault.core.session.SetupGateway
import dev.myvault.feature.lock.PinBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.crypto.Cipher

/** First access steps, in order (ADR 0009, D1). */
enum class SetupStep { WARNING, CREATE_PIN, CONFIRM_PIN, CREATING, OFFER_BIOMETRICS, ENROLLING }

enum class SetupMessage { PIN_MISMATCH, CREATE_FAILED, BIOMETRIC_FAILED }

data class SetupUiState(
    val step: SetupStep = SetupStep.WARNING,
    val filledDigits: Int = 0,
    val pinLength: Int = Pin.LENGTH,
    val message: SetupMessage? = null,
)

/**
 * First access: warning that there is no recovery → PIN → confirmation →
 * creation with progress (~3 s, in the application scope) → biometric offer
 * when available (fingerprint only, D5). Digits live in wiped [PinBuffer]s.
 * A lock event (D2) wipes a partial entry and restarts at the warning; a
 * creation already running is not interrupted.
 */
class SetupViewModel(
    private val gateway: SetupGateway,
) : ViewModel() {
    private val first = PinBuffer()
    private val second = PinBuffer()
    private val mutableUiState = MutableStateFlow(SetupUiState())
    val uiState: StateFlow<SetupUiState> = mutableUiState.asStateFlow()

    private val mutableBiometricPrompt = MutableStateFlow<Cipher?>(null)
    val biometricPrompt: StateFlow<Cipher?> = mutableBiometricPrompt.asStateFlow()
    private var enrollmentCipher: Cipher? = null

    init {
        viewModelScope.launch { gateway.lockEvents.drop(1).collect { onLocked() } }
    }

    fun onWarningAccepted() {
        if (uiState.value.step != SetupStep.WARNING) return
        mutableUiState.value = SetupUiState(step = SetupStep.CREATE_PIN)
    }

    fun onDigit(digit: Int) {
        when (uiState.value.step) {
            SetupStep.CREATE_PIN -> {
                first.append(digit)
                if (first.isComplete) {
                    mutableUiState.value = SetupUiState(step = SetupStep.CONFIRM_PIN)
                } else {
                    mutableUiState.update { it.copy(filledDigits = first.count, message = null) }
                }
            }

            SetupStep.CONFIRM_PIN -> {
                second.append(digit)
                mutableUiState.update { it.copy(filledDigits = second.count) }
                if (second.isComplete) confirm()
            }

            else -> {}
        }
    }

    fun onBackspace() {
        when (uiState.value.step) {
            SetupStep.CREATE_PIN -> first.removeLast()
            SetupStep.CONFIRM_PIN -> second.removeLast()
            else -> return
        }
        val count = if (uiState.value.step == SetupStep.CREATE_PIN) first.count else second.count
        mutableUiState.update { it.copy(filledDigits = count) }
    }

    /** "Back" on a PIN step: confirmation → new PIN, new PIN → warning. */
    fun onBack() {
        when (uiState.value.step) {
            SetupStep.CONFIRM_PIN -> {
                wipeEntries()
                mutableUiState.value = SetupUiState(step = SetupStep.CREATE_PIN)
            }

            SetupStep.CREATE_PIN -> {
                wipeEntries()
                mutableUiState.value = SetupUiState(step = SetupStep.WARNING)
            }

            else -> {}
        }
    }

    fun onEnableBiometrics() {
        if (uiState.value.step != SetupStep.OFFER_BIOMETRICS) return
        mutableUiState.update { it.copy(step = SetupStep.ENROLLING, message = null) }
        viewModelScope.launch {
            when (val start = gateway.beginBiometricEnrollmentFromSession()) {
                is EnrollmentStart.Ready -> {
                    enrollmentCipher = start.cipher
                    mutableBiometricPrompt.value = start.cipher
                }

                else -> {
                    biometricFailed()
                }
            }
        }
    }

    fun onBiometricPromptShown() {
        mutableBiometricPrompt.value = null
    }

    fun onBiometricSucceeded() {
        val cipher = enrollmentCipher ?: return
        enrollmentCipher = null
        viewModelScope.launch {
            if (gateway.completeBiometricEnrollment(cipher)) gateway.finishSetup() else biometricFailed()
        }
    }

    fun onBiometricDismissed(isError: Boolean) {
        enrollmentCipher = null
        gateway.cancelBiometricEnrollment()
        mutableUiState.update {
            it.copy(step = SetupStep.OFFER_BIOMETRICS, message = if (isError) SetupMessage.BIOMETRIC_FAILED else null)
        }
    }

    fun onSkipBiometrics() {
        gateway.cancelBiometricEnrollment()
        gateway.finishSetup()
    }

    private fun confirm() {
        if (!first.matches(second)) {
            wipeEntries()
            mutableUiState.value = SetupUiState(step = SetupStep.CREATE_PIN, message = SetupMessage.PIN_MISMATCH)
            return
        }
        val pin = first.takePin()
        wipeEntries()
        mutableUiState.value = SetupUiState(step = SetupStep.CREATING)
        viewModelScope.launch {
            when (gateway.createVault(pin)) {
                CreateResult.Created -> {
                    if (gateway.isBiometricAvailable()) {
                        mutableUiState.value = SetupUiState(step = SetupStep.OFFER_BIOMETRICS)
                    } else {
                        gateway.finishSetup()
                    }
                }

                // The gate now shows the lock screen.
                CreateResult.Superseded -> {
                    mutableUiState.value = SetupUiState()
                }

                CreateResult.Failed -> {
                    mutableUiState.value =
                        SetupUiState(step = SetupStep.CREATE_PIN, message = SetupMessage.CREATE_FAILED)
                }
            }
        }
    }

    private fun biometricFailed() {
        enrollmentCipher = null
        gateway.cancelBiometricEnrollment()
        mutableUiState.update { it.copy(step = SetupStep.OFFER_BIOMETRICS, message = SetupMessage.BIOMETRIC_FAILED) }
    }

    private fun onLocked() {
        if (uiState.value.step == SetupStep.CREATING) return
        wipeEntries()
        enrollmentCipher = null
        mutableBiometricPrompt.value = null
        mutableUiState.value = SetupUiState()
    }

    private fun wipeEntries() {
        first.wipe()
        second.wipe()
    }

    override fun onCleared() {
        wipeEntries()
    }

    companion object {
        val Factory =
            viewModelFactory {
                initializer { SetupViewModel(vaultContainer().vaultAccess) }
            }
    }
}
