package dev.myvault.feature.lock

import dev.myvault.core.session.BiometricUnlockPreparation
import dev.myvault.core.session.BiometricUnlockResult
import dev.myvault.core.session.PinChangeNotice
import dev.myvault.core.session.PinUnlockResult
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LockViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val gateway = FakeLockGateway()

    private fun LockViewModel.type(digits: String) = digits.forEach { onDigit(it - '0') }

    @Test
    fun startsEmptyWithSixDigitPinAndNoBiometrics() =
        runTest(main.dispatcher) {
            val viewModel = LockViewModel(gateway)
            runCurrent()
            val state = viewModel.uiState.value
            assertEquals(0, state.filledDigits)
            assertEquals(6, state.pinLength)
            assertTrue(state.keypadEnabled)
            assertFalse(state.biometricEnabled)
            assertNull(viewModel.biometricPrompt.value)
        }

    @Test
    fun sixDigitsSubmitThePinAndShowProgress() =
        runTest(main.dispatcher) {
            val viewModel = LockViewModel(gateway)
            gateway.pinGate = CompletableDeferred()
            viewModel.type("80261")
            assertEquals(5, viewModel.uiState.value.filledDigits)
            assertTrue(gateway.pins.isEmpty())

            viewModel.onDigit(3)
            runCurrent()
            assertEquals(listOf("802613"), gateway.pins)
            assertTrue(viewModel.uiState.value.verifying)
            assertFalse(viewModel.uiState.value.keypadEnabled)

            // Keys pressed during the derivation are ignored.
            viewModel.onDigit(1)
            gateway.pinGate!!.complete(Unit)
            runCurrent()
            assertFalse(viewModel.uiState.value.verifying)
            assertEquals(0, viewModel.uiState.value.filledDigits)
            assertEquals(1, gateway.pins.size)
        }

    @Test
    fun wrongPinShowsGenericMessageAndClearsTheEntry() =
        runTest(main.dispatcher) {
            gateway.pinResult = PinUnlockResult.WrongPin(0)
            val viewModel = LockViewModel(gateway)
            viewModel.type("111111")
            runCurrent()
            assertEquals(LockMessage.WRONG_PIN, viewModel.uiState.value.message)
            assertEquals(0, viewModel.uiState.value.filledDigits)
            assertTrue(viewModel.uiState.value.keypadEnabled)

            viewModel.onDigit(1)
            assertNull(viewModel.uiState.value.message)
        }

    @Test
    fun delayAfterWrongPinDisablesTheKeypadUntilItEnds() =
        runTest(main.dispatcher) {
            gateway.pinResult = PinUnlockResult.WrongPin(30_000)
            val viewModel = LockViewModel(gateway)
            viewModel.type("111111")
            runCurrent()
            assertEquals(30L, viewModel.uiState.value.lockoutSeconds)
            assertFalse(viewModel.uiState.value.keypadEnabled)
            viewModel.onDigit(1)
            assertEquals(0, viewModel.uiState.value.filledDigits)

            advanceTimeBy(10_001)
            assertEquals(20L, viewModel.uiState.value.lockoutSeconds)
            advanceTimeBy(20_000)
            runCurrent()
            assertEquals(0L, viewModel.uiState.value.lockoutSeconds)
            assertTrue(viewModel.uiState.value.keypadEnabled)
        }

    @Test
    fun pendingDelayIsShownWhenTheScreenOpens() =
        runTest(main.dispatcher) {
            gateway.lockoutMs = 4_500
            val viewModel = LockViewModel(gateway)
            runCurrent()
            assertEquals(5L, viewModel.uiState.value.lockoutSeconds)
            assertFalse(viewModel.uiState.value.keypadEnabled)
        }

    @Test
    fun throttledResultStartsTheCountdown() =
        runTest(main.dispatcher) {
            gateway.pinResult = PinUnlockResult.Throttled(2_000)
            val viewModel = LockViewModel(gateway)
            viewModel.type("802613")
            runCurrent()
            assertEquals(2L, viewModel.uiState.value.lockoutSeconds)
            assertNull(viewModel.uiState.value.message)
        }

    @Test
    fun failureShowsGenericError() =
        runTest(main.dispatcher) {
            gateway.pinResult = PinUnlockResult.Failed
            val viewModel = LockViewModel(gateway)
            viewModel.type("802613")
            runCurrent()
            assertEquals(LockMessage.GENERIC_ERROR, viewModel.uiState.value.message)
        }

    @Test
    fun backspaceRemovesOneDigit() =
        runTest(main.dispatcher) {
            val viewModel = LockViewModel(gateway)
            viewModel.type("12")
            viewModel.onBackspace()
            assertEquals(1, viewModel.uiState.value.filledDigits)
            viewModel.onBackspace()
            viewModel.onBackspace()
            assertEquals(0, viewModel.uiState.value.filledDigits)
        }

    @Test
    fun enabledBiometricsPromptAutomaticallyAndUnlock() =
        runTest(main.dispatcher) {
            val ready = readyPreparation()
            gateway.preparation = ready
            val viewModel = LockViewModel(gateway)
            runCurrent()
            assertNull("nothing is prepared before the screen resumes", viewModel.biometricPrompt.value)
            viewModel.onResumed()
            runCurrent()
            assertTrue(viewModel.uiState.value.biometricEnabled)
            assertSame(ready.cipher, viewModel.biometricPrompt.value)

            viewModel.onBiometricPromptShown()
            assertNull(viewModel.biometricPrompt.value)
            viewModel.onBiometricSucceeded()
            runCurrent()
            assertEquals(listOf(ready), gateway.completed)
        }

    @Test
    fun invalidatedBiometricsAreAnnouncedOnce() =
        runTest(main.dispatcher) {
            gateway.preparation = BiometricUnlockPreparation.Removed
            val viewModel = LockViewModel(gateway)
            viewModel.onResumed()
            runCurrent()
            assertTrue(viewModel.uiState.value.biometricRemoved)
            assertFalse(viewModel.uiState.value.biometricEnabled)
            assertNull(viewModel.biometricPrompt.value)

            // Slot already removed: the next lock screen shows no notice.
            gateway.preparation = BiometricUnlockPreparation.NotEnabled
            gateway.lock()
            viewModel.onResumed()
            runCurrent()
            assertFalse(viewModel.uiState.value.biometricRemoved)
        }

    @Test
    fun invalidationFoundAtCompletionDisablesBiometrics() =
        runTest(main.dispatcher) {
            gateway.preparation = readyPreparation()
            gateway.biometricResult = BiometricUnlockResult.Removed
            val viewModel = LockViewModel(gateway)
            viewModel.onResumed()
            runCurrent()
            viewModel.onBiometricSucceeded()
            runCurrent()
            assertTrue(viewModel.uiState.value.biometricRemoved)
            assertFalse(viewModel.uiState.value.biometricEnabled)
        }

    @Test
    fun dismissedPromptPreparesAFreshCipherWithoutPromptingAgain() =
        runTest(main.dispatcher) {
            gateway.preparation = readyPreparation()
            val viewModel = LockViewModel(gateway)
            viewModel.onResumed()
            runCurrent()
            viewModel.onBiometricPromptShown()

            viewModel.onBiometricDismissed(isError = false)
            runCurrent()
            assertNull(viewModel.uiState.value.message)
            assertEquals(2, gateway.preparations)
            assertNull(viewModel.biometricPrompt.value)

            viewModel.onBiometricDismissed(isError = true)
            runCurrent()
            assertEquals(LockMessage.BIOMETRIC_ERROR, viewModel.uiState.value.message)

            viewModel.onBiometricRequested()
            assertTrue(viewModel.biometricPrompt.value != null)
        }

    @Test
    fun lockEventWipesPartialEntryAndPromptsAgainOnResume() =
        runTest(main.dispatcher) {
            gateway.preparation = readyPreparation()
            val viewModel = LockViewModel(gateway)
            viewModel.onResumed()
            runCurrent()
            viewModel.onBiometricPromptShown()
            viewModel.type("1234")
            gateway.pinResult = PinUnlockResult.WrongPin(0)

            // Locked in onStop: nothing touches K_bio while the device may be locked.
            gateway.lock()
            runCurrent()
            assertEquals(0, viewModel.uiState.value.filledDigits)
            assertEquals(1, gateway.preparations)
            assertNull(viewModel.biometricPrompt.value)

            // Back in the foreground: prepared again and prompted once.
            viewModel.onResumed()
            runCurrent()
            assertEquals(2, gateway.preparations)
            assertTrue(viewModel.biometricPrompt.value != null)
            viewModel.onBiometricPromptShown()
            viewModel.onResumed()
            runCurrent()
            assertNull(viewModel.biometricPrompt.value)

            // The wiped digits are not submitted with the next ones.
            viewModel.type("802613")
            runCurrent()
            assertEquals(listOf("802613"), gateway.pins)
        }

    @Test
    fun pinChangeNoticeIsShownWhileTheGatewayHasOne() =
        runTest(main.dispatcher) {
            val viewModel = LockViewModel(gateway)
            runCurrent()
            assertNull(viewModel.uiState.value.pinChangeNotice)
            gateway.pinChangeNotice.value = PinChangeNotice.COMPLETED
            runCurrent()
            assertEquals(PinChangeNotice.COMPLETED, viewModel.uiState.value.pinChangeNotice)
            gateway.pinChangeNotice.value = null
            runCurrent()
            assertNull(viewModel.uiState.value.pinChangeNotice)
        }
}
