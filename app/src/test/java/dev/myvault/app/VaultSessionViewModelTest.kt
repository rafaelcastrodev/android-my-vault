package dev.myvault.app

import dev.myvault.app.navigation.TopLevelDestination
import dev.myvault.app.navigation.VaultRoute
import dev.myvault.core.session.GateState
import dev.myvault.core.session.SessionGateway
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VaultSessionViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private class FakeSessionGateway : SessionGateway {
        override val gateState = MutableStateFlow(GateState.LOCKED)
        override val lockEvents = MutableStateFlow(0L)
        var locks = 0

        override fun lock() {
            locks++
            lockEvents.value += 1
            gateState.value = GateState.LOCKED
        }
    }

    private val gateway = FakeSessionGateway()

    @Test
    fun mirrorsTheApplicationGate() =
        runTest(main.dispatcher) {
            val viewModel = VaultSessionViewModel(gateway)
            assertEquals(GateState.LOCKED, viewModel.gateState.value)
            gateway.gateState.value = GateState.UNLOCKED
            assertEquals(GateState.UNLOCKED, viewModel.gateState.value)
        }

    @Test
    fun lockDelegatesAndDiscardsTheBackStack() =
        runTest(main.dispatcher) {
            val viewModel = VaultSessionViewModel(gateway)
            runCurrent()
            gateway.gateState.value = GateState.UNLOCKED
            viewModel.navigator.selectTopLevel(TopLevelDestination.SETTINGS)

            viewModel.lock()
            runCurrent()

            assertEquals(1, gateway.locks)
            assertEquals(GateState.LOCKED, viewModel.gateState.value)
            assertEquals(listOf(VaultRoute.Gallery), viewModel.navigator.backStack.value)
        }

    @Test
    fun lockFromLifecycleAlsoResetsTheBackStack() =
        runTest(main.dispatcher) {
            val viewModel = VaultSessionViewModel(gateway)
            runCurrent()
            viewModel.navigator.selectTopLevel(TopLevelDestination.FOLDERS)
            // onStop locks through the access object, not through this ViewModel.
            gateway.lockEvents.value += 1
            runCurrent()
            assertEquals(listOf(VaultRoute.Gallery), viewModel.navigator.backStack.value)
        }
}
