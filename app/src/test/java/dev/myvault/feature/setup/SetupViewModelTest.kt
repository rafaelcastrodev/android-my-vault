package dev.myvault.feature.setup

import dev.myvault.core.session.CreateResult
import dev.myvault.core.session.EnrollmentStart
import dev.myvault.feature.lock.FakeSetupGateway
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SetupViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val gateway = FakeSetupGateway()

    private fun SetupViewModel.type(digits: String) = digits.forEach { onDigit(it - '0') }

    private fun step(viewModel: SetupViewModel) = viewModel.uiState.value.step

    @Test
    fun stepsFollowTheApprovedOrder() =
        runTest(main.dispatcher) {
            val viewModel = SetupViewModel(gateway)
            gateway.createGate = CompletableDeferred()
            assertEquals(SetupStep.WARNING, step(viewModel))
            // The keypad does nothing before the warning is accepted.
            viewModel.type("123")
            assertEquals(0, viewModel.uiState.value.filledDigits)

            viewModel.onWarningAccepted()
            assertEquals(SetupStep.CREATE_PIN, step(viewModel))
            viewModel.type("80261")
            assertEquals(5, viewModel.uiState.value.filledDigits)
            viewModel.onDigit(3)
            assertEquals(SetupStep.CONFIRM_PIN, step(viewModel))
            assertEquals(0, viewModel.uiState.value.filledDigits)

            viewModel.type("802613")
            assertEquals(SetupStep.CREATING, step(viewModel))
            runCurrent()
            assertEquals(listOf("802613"), gateway.createdPins)

            gateway.createGate!!.complete(Unit)
            runCurrent()
            assertEquals(SetupStep.OFFER_BIOMETRICS, step(viewModel))
            assertEquals(0, gateway.finished)

            viewModel.onSkipBiometrics()
            assertEquals(1, gateway.finished)
        }

    @Test
    fun mismatchRestartsWithoutCreating() =
        runTest(main.dispatcher) {
            val viewModel = SetupViewModel(gateway)
            viewModel.onWarningAccepted()
            viewModel.type("802613")
            viewModel.type("802614")
            runCurrent()
            assertEquals(SetupStep.CREATE_PIN, step(viewModel))
            assertEquals(SetupMessage.PIN_MISMATCH, viewModel.uiState.value.message)
            assertTrue(gateway.createdPins.isEmpty())

            // The first entry was wiped: a new pair is required.
            viewModel.type("111111")
            viewModel.type("111111")
            runCurrent()
            assertEquals(listOf("111111"), gateway.createdPins)
        }

    @Test
    fun withoutBiometricsSetupFinishesAfterCreation() =
        runTest(main.dispatcher) {
            gateway.biometricAvailable = false
            val viewModel = SetupViewModel(gateway)
            viewModel.onWarningAccepted()
            viewModel.type("802613802613")
            runCurrent()
            assertEquals(1, gateway.finished)
        }

    @Test
    fun creationFailureReturnsToPinWithGenericError() =
        runTest(main.dispatcher) {
            gateway.createResult = CreateResult.Failed
            val viewModel = SetupViewModel(gateway)
            viewModel.onWarningAccepted()
            viewModel.type("802613802613")
            runCurrent()
            assertEquals(SetupStep.CREATE_PIN, step(viewModel))
            assertEquals(SetupMessage.CREATE_FAILED, viewModel.uiState.value.message)
        }

    @Test
    fun enablingBiometricsPromptsThenFinishes() =
        runTest(main.dispatcher) {
            val start = gateway.enrollment as EnrollmentStart.Ready
            val viewModel = SetupViewModel(gateway)
            viewModel.onWarningAccepted()
            viewModel.type("802613802613")
            runCurrent()

            viewModel.onEnableBiometrics()
            runCurrent()
            assertEquals(SetupStep.ENROLLING, step(viewModel))
            assertSame(start.cipher, viewModel.biometricPrompt.value)
            viewModel.onBiometricPromptShown()
            assertNull(viewModel.biometricPrompt.value)

            viewModel.onBiometricSucceeded()
            runCurrent()
            assertEquals(listOf(start.cipher), gateway.completedCiphers)
            assertEquals(1, gateway.finished)
        }

    @Test
    fun failedOrCancelledEnrollmentStaysOnTheOffer() =
        runTest(main.dispatcher) {
            val viewModel = SetupViewModel(gateway)
            viewModel.onWarningAccepted()
            viewModel.type("802613802613")
            runCurrent()

            viewModel.onEnableBiometrics()
            runCurrent()
            viewModel.onBiometricDismissed(isError = false)
            assertEquals(SetupStep.OFFER_BIOMETRICS, step(viewModel))
            assertNull(viewModel.uiState.value.message)
            assertEquals(1, gateway.cancelled)

            gateway.enrollment = EnrollmentStart.Failed
            viewModel.onEnableBiometrics()
            runCurrent()
            assertEquals(SetupStep.OFFER_BIOMETRICS, step(viewModel))
            assertEquals(SetupMessage.BIOMETRIC_FAILED, viewModel.uiState.value.message)
            assertEquals(0, gateway.finished)
        }

    @Test
    fun lockEventWipesPartialEntryAndRestarts() =
        runTest(main.dispatcher) {
            val viewModel = SetupViewModel(gateway)
            runCurrent()
            viewModel.onWarningAccepted()
            viewModel.type("802613")
            viewModel.type("80")

            gateway.lock()
            runCurrent()
            assertEquals(SetupStep.WARNING, step(viewModel))
            assertEquals(0, viewModel.uiState.value.filledDigits)

            viewModel.onWarningAccepted()
            viewModel.type("111111111111")
            runCurrent()
            assertEquals(listOf("111111"), gateway.createdPins)
        }

    @Test
    fun lockEventDoesNotInterruptCreation() =
        runTest(main.dispatcher) {
            gateway.createGate = CompletableDeferred()
            val viewModel = SetupViewModel(gateway)
            runCurrent()
            viewModel.onWarningAccepted()
            viewModel.type("802613802613")
            runCurrent()
            gateway.lock()
            runCurrent()
            assertEquals(SetupStep.CREATING, step(viewModel))
        }

    @Test
    fun backGoesFromConfirmationToNewPinToWarning() =
        runTest(main.dispatcher) {
            val viewModel = SetupViewModel(gateway)
            viewModel.onWarningAccepted()
            viewModel.type("802613")
            viewModel.onBack()
            assertEquals(SetupStep.CREATE_PIN, step(viewModel))
            assertEquals(0, viewModel.uiState.value.filledDigits)
            viewModel.onBack()
            assertEquals(SetupStep.WARNING, step(viewModel))
        }
}
