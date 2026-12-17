package dev.myvault.feature.settings

import dev.myvault.core.session.EnrollmentStart
import dev.myvault.feature.lock.FakeBiometricSettingsGateway
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val gateway = FakeBiometricSettingsGateway()

    private fun SettingsViewModel.type(digits: String) = digits.forEach { onDigit(it - '0') }

    @Test
    fun enablingAsksForThePinThenTheFingerprint() =
        runTest(main.dispatcher) {
            val viewModel = SettingsViewModel(gateway)
            runCurrent()
            assertTrue(viewModel.uiState.value.showBiometricToggle)
            assertFalse(viewModel.uiState.value.biometricEnabled)

            viewModel.onBiometricToggled(true)
            assertTrue(viewModel.uiState.value.pinEntry != null)
            viewModel.type("802613")
            runCurrent()
            assertEquals(listOf("802613"), gateway.pins)
            assertTrue(
                viewModel.uiState.value.pinEntry!!
                    .awaitingBiometric,
            )
            assertTrue(viewModel.biometricPrompt.value != null)

            viewModel.onBiometricPromptShown()
            viewModel.onBiometricSucceeded()
            runCurrent()
            assertNull(viewModel.uiState.value.pinEntry)
            assertTrue(viewModel.uiState.value.biometricEnabled)
            assertEquals(SettingsMessage.BIOMETRIC_ENABLED, viewModel.uiState.value.message)
        }

    @Test
    fun wrongPinStaysOnTheEntryWithDelay() =
        runTest(main.dispatcher) {
            gateway.start = EnrollmentStart.WrongPin(30_000)
            val viewModel = SettingsViewModel(gateway)
            viewModel.onBiometricToggled(true)
            viewModel.type("111111")
            runCurrent()
            val entry = viewModel.uiState.value.pinEntry!!
            assertTrue(entry.wrongPin)
            assertEquals(30L, entry.lockoutSeconds)
            assertFalse(entry.keypadEnabled)
        }

    @Test
    fun disablingNeedsNoPin() =
        runTest(main.dispatcher) {
            gateway.enabled = true
            val viewModel = SettingsViewModel(gateway)
            runCurrent()
            viewModel.onBiometricToggled(false)
            runCurrent()
            assertFalse(viewModel.uiState.value.biometricEnabled)
            assertNull(viewModel.uiState.value.pinEntry)
            assertTrue(gateway.pins.isEmpty())
        }

    @Test
    fun cancellingTheEntryDropsThePendingEnrollment() =
        runTest(main.dispatcher) {
            val viewModel = SettingsViewModel(gateway)
            viewModel.onBiometricToggled(true)
            viewModel.type("12")
            viewModel.onPinEntryCancelled()
            assertNull(viewModel.uiState.value.pinEntry)
            assertEquals(1, gateway.cancelled)
        }

    @Test
    fun toggleHiddenWithoutSensorUnlessEnabled() =
        runTest(main.dispatcher) {
            gateway.available = false
            val viewModel = SettingsViewModel(gateway)
            runCurrent()
            assertFalse(viewModel.uiState.value.showBiometricToggle)
        }
}
