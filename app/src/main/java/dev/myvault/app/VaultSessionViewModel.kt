package dev.myvault.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.myvault.app.navigation.VaultNavigator
import dev.myvault.core.session.GateState
import dev.myvault.core.session.SessionGateway
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Activity-scoped view of the application-scoped session (ADR 0009, D3): it
 * only observes the gate and owns the back stack of the unlocked area. Keys
 * and database live in `VaultSession`; process death always restarts locked.
 */
class VaultSessionViewModel(
    private val gateway: SessionGateway,
) : ViewModel() {
    val navigator = VaultNavigator()

    val gateState: StateFlow<GateState> = gateway.gateState

    init {
        // Every lock discards the back stack: the next unlock opens at the gallery.
        viewModelScope.launch { gateway.lockEvents.collect { navigator.reset() } }
    }

    fun lock() = gateway.lock()

    companion object {
        val Factory =
            viewModelFactory {
                initializer { VaultSessionViewModel(vaultContainer().vaultAccess) }
            }
    }
}
