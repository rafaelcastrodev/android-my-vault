package dev.myvault.feature.settings

import dev.myvault.core.session.EnrollmentStart
import dev.myvault.data.settings.AutoLockPreference
import dev.myvault.data.settings.StorageSummary
import dev.myvault.domain.model.AutoLockTimeout
import dev.myvault.feature.lock.FakeBiometricSettingsGateway
import dev.myvault.feature.lock.FakePinChangeGateway
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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
    private val pinChange = FakePinChangeGateway()
    private val autoLock = FakeAutoLockPreference()
    private var summary: StorageSummary? = StorageSummary(4, 2, 10_000, 99_000)

    private class FakeAutoLockPreference : AutoLockPreference {
        override val autoLock = MutableStateFlow(AutoLockTimeout.IMMEDIATE)
        var stores = true
        val stored = mutableListOf<AutoLockTimeout>()

        override suspend fun setAutoLock(timeout: AutoLockTimeout): Boolean {
            if (!stores) return false
            stored += timeout
            autoLock.value = timeout
            return true
        }
    }

    private fun viewModel() = SettingsViewModel(gateway, pinChange, autoLock, { summary }, "1.2.3")

    private fun SettingsViewModel.type(digits: String) = digits.forEach { onDigit(it - '0') }

    @Test
    fun enablingAsksForThePinThenTheFingerprint() =
        runTest(main.dispatcher) {
            val viewModel = viewModel()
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
            val viewModel = viewModel()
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
            val viewModel = viewModel()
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
            val viewModel = viewModel()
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
            val viewModel = viewModel()
            runCurrent()
            assertFalse(viewModel.uiState.value.showBiometricToggle)
        }

    @Test
    fun showsVersionStorageAndTheAutoLockTime() =
        runTest(main.dispatcher) {
            autoLock.autoLock.value = AutoLockTimeout.MINUTE_1
            val viewModel = viewModel()
            assertEquals(StorageState.Loading, viewModel.uiState.value.storage)
            runCurrent()
            val state = viewModel.uiState.value
            assertEquals("1.2.3", state.version)
            assertEquals(StorageState.Ready(StorageSummary(4, 2, 10_000, 99_000)), state.storage)
            assertEquals(AutoLockTimeout.MINUTE_1, state.autoLock)
        }

    @Test
    fun storageUnavailableWhenItCannotBeComputed() =
        runTest(main.dispatcher) {
            summary = null
            val viewModel = viewModel()
            runCurrent()
            assertEquals(StorageState.Unavailable, viewModel.uiState.value.storage)
        }

    @Test
    fun choosingAnAutoLockTimeStoresIt() =
        runTest(main.dispatcher) {
            val viewModel = viewModel()
            viewModel.onAutoLockClicked()
            assertTrue(viewModel.uiState.value.choosingAutoLock)
            viewModel.onAutoLockSelected(AutoLockTimeout.MINUTES_5)
            runCurrent()
            assertFalse(viewModel.uiState.value.choosingAutoLock)
            assertEquals(listOf(AutoLockTimeout.MINUTES_5), autoLock.stored)
            assertEquals(AutoLockTimeout.MINUTES_5, viewModel.uiState.value.autoLock)
            assertNull(viewModel.uiState.value.message)
        }

    @Test
    fun autoLockThatCannotBeStoredShowsAMessage() =
        runTest(main.dispatcher) {
            autoLock.stores = false
            val viewModel = viewModel()
            viewModel.onAutoLockSelected(AutoLockTimeout.SECONDS_30)
            runCurrent()
            assertEquals(SettingsMessage.AUTO_LOCK_FAILED, viewModel.uiState.value.message)
            assertEquals(AutoLockTimeout.IMMEDIATE, viewModel.uiState.value.autoLock)
        }

    @Test
    fun pinChangeEndsWithAMessage() =
        runTest(main.dispatcher) {
            val viewModel = viewModel()
            viewModel.onChangePinRequested()
            assertEquals(
                PinChangeStep.CURRENT,
                viewModel.pinChange.state.value!!
                    .step,
            )
            // The biometric toggle is ignored while the PIN change is open.
            viewModel.onBiometricToggled(true)
            assertNull(viewModel.uiState.value.pinEntry)
            "802613".forEach { viewModel.pinChange.onDigit(it - '0') }
            runCurrent()
            "591847".forEach { viewModel.pinChange.onDigit(it - '0') }
            "591847".forEach { viewModel.pinChange.onDigit(it - '0') }
            runCurrent()
            assertNull(viewModel.pinChange.state.value)
            assertEquals(SettingsMessage.PIN_CHANGED, viewModel.uiState.value.message)
            assertEquals(listOf("591847"), pinChange.changedTo)
        }
}
