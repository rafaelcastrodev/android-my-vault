package dev.myvault.app

import androidx.lifecycle.ViewModel
import dev.myvault.app.navigation.VaultNavigator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LockState { LOCKED, UNLOCKED }

/**
 * Activity-scoped session: lock state plus the back stack of the unlocked area. Survives
 * configuration changes; process death always restarts [LockState.LOCKED].
 *
 * M1 has no authentication: [unlock] is called by the placeholder lock screen. Milestone M4
 * replaces that with PIN/biometric verification and adds automatic locking.
 */
class VaultSessionViewModel : ViewModel() {
    val navigator = VaultNavigator()

    private val mutableLockState = MutableStateFlow(LockState.LOCKED)
    val lockState: StateFlow<LockState> = mutableLockState.asStateFlow()

    fun unlock() {
        navigator.reset()
        mutableLockState.value = LockState.UNLOCKED
    }

    fun lock() {
        mutableLockState.value = LockState.LOCKED
        navigator.reset()
    }
}
