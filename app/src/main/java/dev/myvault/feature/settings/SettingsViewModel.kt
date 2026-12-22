package dev.myvault.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.myvault.BuildConfig
import dev.myvault.app.vaultContainer
import dev.myvault.core.security.Pin
import dev.myvault.core.session.BiometricSettingsGateway
import dev.myvault.core.session.EnrollmentStart
import dev.myvault.core.session.PinChangeGateway
import dev.myvault.data.settings.AutoLockPreference
import dev.myvault.data.settings.StorageSummary
import dev.myvault.data.settings.StorageSummarySource
import dev.myvault.domain.model.AutoLockTimeout
import dev.myvault.feature.lock.PinBuffer
import dev.myvault.feature.lock.lockoutCountdown
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.crypto.Cipher

enum class SettingsMessage {
    BIOMETRIC_ENABLED,
    BIOMETRIC_DISABLED,
    BIOMETRIC_FAILED,
    AUTO_LOCK_FAILED,
    PIN_CHANGED,
    PIN_CHANGE_FAILED,
}

/** Storage section (ADR 0019): computed in IO when the screen opens. */
sealed interface StorageState {
    data object Loading : StorageState

    data class Ready(
        val summary: StorageSummary,
    ) : StorageState

    data object Unavailable : StorageState
}

/** Current-PIN entry shown while enabling biometrics (D5). */
data class BiometricPinEntry(
    val filledDigits: Int = 0,
    val pinLength: Int = Pin.LENGTH,
    val verifying: Boolean = false,
    val wrongPin: Boolean = false,
    val lockoutSeconds: Long = 0,
    val awaitingBiometric: Boolean = false,
) {
    val keypadEnabled: Boolean get() = !verifying && !awaitingBiometric && lockoutSeconds == 0L
}

data class SettingsUiState(
    val biometricAvailable: Boolean = false,
    val biometricEnabled: Boolean = false,
    val pinEntry: BiometricPinEntry? = null,
    val message: SettingsMessage? = null,
    val autoLock: AutoLockTimeout = AutoLockTimeout.DEFAULT,
    /** The auto-lock option dialog is open. */
    val choosingAutoLock: Boolean = false,
    val storage: StorageState = StorageState.Loading,
    val version: String = "",
) {
    /** The toggle stays visible while enabled, so it can be turned off even without a sensor. */
    val showBiometricToggle: Boolean get() = biometricAvailable || biometricEnabled
}

/**
 * Settings (spec RF-11): biometric toggle (ADR 0009 D1/D5), PIN change,
 * auto-lock time, storage and about (ADR 0019). Enabling biometrics asks for
 * the current PIN (counted by the attempt limiter) and then the fingerprint;
 * disabling needs no PIN. Entry-scoped: cleared when the app locks.
 */
class SettingsViewModel(
    private val gateway: BiometricSettingsGateway,
    pinChangeGateway: PinChangeGateway,
    private val autoLockPreference: AutoLockPreference,
    private val storage: StorageSummarySource,
    version: String,
) : ViewModel() {
    private val buffer = PinBuffer()
    private val mutableUiState = MutableStateFlow(SettingsUiState(version = version))
    val uiState: StateFlow<SettingsUiState> = mutableUiState.asStateFlow()

    /** PIN change sub-flow (ADR 0019, D3). */
    val pinChange = PinChangeFlow(pinChangeGateway, viewModelScope)

    private val mutableBiometricPrompt = MutableStateFlow<Cipher?>(null)
    val biometricPrompt: StateFlow<Cipher?> = mutableBiometricPrompt.asStateFlow()
    private var enrollmentCipher: Cipher? = null
    private var countdownJob: Job? = null

    init {
        refresh()
        viewModelScope.launch {
            autoLockPreference.autoLock.collect { timeout -> mutableUiState.update { it.copy(autoLock = timeout) } }
        }
        viewModelScope.launch {
            pinChange.outcome.collect { outcome ->
                if (outcome == null) return@collect
                pinChange.consumeOutcome()
                val message =
                    when (outcome) {
                        PinChangeOutcome.CHANGED -> SettingsMessage.PIN_CHANGED
                        PinChangeOutcome.FAILED -> SettingsMessage.PIN_CHANGE_FAILED
                    }
                mutableUiState.update { it.copy(message = message) }
            }
        }
        viewModelScope.launch {
            val summary = storage.summary()
            mutableUiState.update {
                it.copy(storage = summary?.let(StorageState::Ready) ?: StorageState.Unavailable)
            }
        }
    }

    fun onChangePinRequested() {
        if (uiState.value.pinEntry != null) return
        pinChange.open()
    }

    fun onAutoLockClicked() {
        mutableUiState.update { it.copy(choosingAutoLock = true) }
    }

    fun onAutoLockDismissed() {
        mutableUiState.update { it.copy(choosingAutoLock = false) }
    }

    fun onAutoLockSelected(timeout: AutoLockTimeout) {
        mutableUiState.update { it.copy(choosingAutoLock = false) }
        viewModelScope.launch {
            if (!autoLockPreference.setAutoLock(timeout)) {
                mutableUiState.update { it.copy(message = SettingsMessage.AUTO_LOCK_FAILED) }
            }
        }
    }

    fun onBiometricToggled(enabled: Boolean) {
        if (uiState.value.pinEntry != null || pinChange.state.value != null) return
        if (enabled) {
            buffer.wipe()
            mutableUiState.update { it.copy(pinEntry = BiometricPinEntry(), message = null) }
        } else {
            viewModelScope.launch {
                gateway.disableBiometrics()
                refresh(SettingsMessage.BIOMETRIC_DISABLED)
            }
        }
    }

    fun onDigit(digit: Int) {
        val entry = uiState.value.pinEntry ?: return
        if (!entry.keypadEnabled) return
        buffer.append(digit)
        updateEntry { it.copy(filledDigits = buffer.count, wrongPin = false) }
        if (buffer.isComplete) submit()
    }

    fun onBackspace() {
        val entry = uiState.value.pinEntry ?: return
        if (!entry.keypadEnabled) return
        buffer.removeLast()
        updateEntry { it.copy(filledDigits = buffer.count) }
    }

    fun onPinEntryCancelled() {
        if (uiState.value.pinEntry?.verifying == true) return
        closeEntry()
    }

    fun onBiometricPromptShown() {
        mutableBiometricPrompt.value = null
    }

    fun onBiometricSucceeded() {
        val cipher = enrollmentCipher ?: return
        enrollmentCipher = null
        viewModelScope.launch {
            val enabled = gateway.completeBiometricEnrollment(cipher)
            closeEntry()
            refresh(if (enabled) SettingsMessage.BIOMETRIC_ENABLED else SettingsMessage.BIOMETRIC_FAILED)
        }
    }

    fun onBiometricDismissed(isError: Boolean) {
        closeEntry()
        refresh(if (isError) SettingsMessage.BIOMETRIC_FAILED else null)
    }

    fun onMessageShown() {
        mutableUiState.update { it.copy(message = null) }
    }

    private fun submit() {
        val pin = buffer.takePin()
        updateEntry { it.copy(verifying = true, wrongPin = false) }
        viewModelScope.launch {
            val start = gateway.beginBiometricEnrollmentWithPin(pin)
            updateEntry { it.copy(verifying = false, filledDigits = 0) }
            when (start) {
                is EnrollmentStart.Ready -> {
                    enrollmentCipher = start.cipher
                    updateEntry { it.copy(awaitingBiometric = true) }
                    mutableBiometricPrompt.value = start.cipher
                }

                is EnrollmentStart.WrongPin -> {
                    updateEntry { it.copy(wrongPin = true) }
                    startCountdown(start.lockoutMs)
                }

                is EnrollmentStart.Throttled -> {
                    startCountdown(start.remainingMs)
                }

                EnrollmentStart.Failed -> {
                    closeEntry()
                    refresh(SettingsMessage.BIOMETRIC_FAILED)
                }
            }
        }
    }

    private fun startCountdown(durationMs: Long) {
        countdownJob?.cancel()
        if (durationMs <= 0) return
        countdownJob =
            viewModelScope.launch {
                lockoutCountdown(durationMs).collect { seconds -> updateEntry { it.copy(lockoutSeconds = seconds) } }
            }
    }

    private fun closeEntry() {
        buffer.wipe()
        countdownJob?.cancel()
        enrollmentCipher = null
        mutableBiometricPrompt.value = null
        gateway.cancelBiometricEnrollment()
        mutableUiState.update { it.copy(pinEntry = null) }
    }

    private fun refresh(message: SettingsMessage? = null) {
        viewModelScope.launch {
            val available = gateway.isBiometricAvailable()
            val enabled = gateway.isBiometricEnabled()
            mutableUiState.update {
                it.copy(biometricAvailable = available, biometricEnabled = enabled, message = message ?: it.message)
            }
        }
    }

    private fun updateEntry(transform: (BiometricPinEntry) -> BiometricPinEntry) {
        mutableUiState.update { state -> state.pinEntry?.let { state.copy(pinEntry = transform(it)) } ?: state }
    }

    override fun onCleared() {
        buffer.wipe()
        gateway.cancelBiometricEnrollment()
        pinChange.reset()
    }

    companion object {
        val Factory =
            viewModelFactory {
                initializer {
                    val container = vaultContainer()
                    SettingsViewModel(
                        gateway = container.vaultAccess,
                        pinChangeGateway = container.vaultAccess,
                        autoLockPreference = container.preferences,
                        storage = container.storageUsage,
                        version = BuildConfig.VERSION_NAME,
                    )
                }
            }
    }
}
