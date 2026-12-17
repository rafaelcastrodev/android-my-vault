package dev.myvault.feature.lock

import androidx.lifecycle.ViewModel
import dev.myvault.core.designsystem.component.PinInputDefaults
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class LockUiState(
    val filledDigits: Int = 0,
    val pinLength: Int = PinInputDefaults.PIN_LENGTH,
)

/**
 * M1 placeholder: counts key presses and accepts any complete entry. Digit values are never
 * received or stored. Milestone M4 replaces this with PIN verification (ADR 0003).
 */
class LockViewModel : ViewModel() {
    private val mutableUiState = MutableStateFlow(LockUiState())
    val uiState: StateFlow<LockUiState> = mutableUiState.asStateFlow()

    /** Registers one digit. Returns true when the entry is complete; the state then resets. */
    fun onDigitEntered(): Boolean {
        val state = mutableUiState.value
        val filled = state.filledDigits + 1
        if (filled < state.pinLength) {
            mutableUiState.value = state.copy(filledDigits = filled)
            return false
        }
        mutableUiState.value = state.copy(filledDigits = 0)
        return true
    }

    fun onBackspace() {
        mutableUiState.update { it.copy(filledDigits = (it.filledDigits - 1).coerceAtLeast(0)) }
    }
}
