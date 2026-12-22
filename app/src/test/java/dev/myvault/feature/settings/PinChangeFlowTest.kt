package dev.myvault.feature.settings

import dev.myvault.core.session.PinChangeResult
import dev.myvault.core.session.PinCheck
import dev.myvault.feature.lock.FakePinChangeGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** States of the PIN change (ADR 0019, D3). */
@OptIn(ExperimentalCoroutinesApi::class)
class PinChangeFlowTest {
    private val gateway = FakePinChangeGateway()

    private fun TestScope.flow() = PinChangeFlow(gateway, backgroundScope).also { it.open() }

    private fun PinChangeFlow.type(digits: String) = digits.forEach { onDigit(it - '0') }

    private val PinChangeFlow.current get() = state.value!!

    @Test
    fun currentThenNewThenConfirmationChangesThePin() =
        runTest {
            val flow = flow()
            assertEquals(PinChangeStep.CURRENT, flow.current.step)
            gateway.checkGate = CompletableDeferred()
            flow.type("802613")
            runCurrent()
            assertTrue(flow.current.verifying)
            assertFalse(flow.current.keypadEnabled)
            assertFalse(flow.current.canCancel)
            gateway.checkGate!!.complete(Unit)
            runCurrent()
            assertEquals(listOf("802613"), gateway.checked)
            assertEquals(PinChangeStep.NEW, flow.current.step)
            assertEquals(0, flow.current.filledDigits)

            flow.type("591847")
            assertEquals(PinChangeStep.CONFIRM, flow.current.step)
            gateway.changeGate = CompletableDeferred()
            flow.type("591847")
            runCurrent()
            assertEquals(PinChangeStep.CHANGING, flow.current.step)
            assertFalse(flow.current.keypadEnabled)
            // Back and cancel cannot abandon the re-seal.
            flow.onBack()
            flow.cancel()
            assertEquals(PinChangeStep.CHANGING, flow.current.step)

            gateway.changeGate!!.complete(Unit)
            runCurrent()
            assertNull(flow.state.value)
            assertEquals(PinChangeOutcome.CHANGED, flow.outcome.value)
            assertEquals(listOf("591847"), gateway.changedTo)
        }

    @Test
    fun wrongCurrentPinShowsTheErrorAndTheDelay() =
        runTest {
            gateway.check = PinCheck.WrongPin(30_000)
            val flow = flow()
            flow.type("111111")
            runCurrent()
            assertEquals(PinChangeStep.CURRENT, flow.current.step)
            assertEquals(PinChangeError.WRONG_PIN, flow.current.error)
            assertEquals(30L, flow.current.lockoutSeconds)
            assertFalse(flow.current.keypadEnabled)
        }

    @Test
    fun throttledCurrentPinOnlyShowsTheDelay() =
        runTest {
            gateway.check = PinCheck.Throttled(65_000)
            val flow = flow()
            flow.type("802613")
            runCurrent()
            assertNull(flow.current.error)
            assertEquals(65L, flow.current.lockoutSeconds)
        }

    @Test
    fun newPinEqualToTheCurrentIsRefusedAtOnce() =
        runTest {
            val flow = flow()
            flow.type("802613")
            runCurrent()
            flow.type("802613")
            assertEquals(PinChangeStep.NEW, flow.current.step)
            assertEquals(PinChangeError.SAME_PIN, flow.current.error)
            assertEquals(0, flow.current.filledDigits)
            assertTrue(gateway.changedTo.isEmpty())
        }

    @Test
    fun mismatchedConfirmationReturnsToTheNewPin() =
        runTest {
            val flow = flow()
            flow.type("802613")
            runCurrent()
            flow.type("591847")
            flow.type("591848")
            assertEquals(PinChangeStep.NEW, flow.current.step)
            assertEquals(PinChangeError.MISMATCH, flow.current.error)
            flow.type("123456")
            flow.type("123456")
            runCurrent()
            assertEquals(listOf("123456"), gateway.changedTo)
        }

    @Test
    fun backFromConfirmationGoesToNewAndBackFromNewCloses() =
        runTest {
            val flow = flow()
            flow.type("802613")
            runCurrent()
            flow.type("591847")
            flow.onBack()
            assertEquals(PinChangeStep.NEW, flow.current.step)
            flow.onBack()
            assertNull(flow.state.value)
            assertTrue(gateway.cancelled > 0)
            assertNull(flow.outcome.value)
        }

    @Test
    fun failedChangeClosesWithFailure() =
        runTest {
            gateway.result = PinChangeResult.FAILED
            val flow = flow()
            flow.type("802613")
            runCurrent()
            flow.type("591847")
            flow.type("591847")
            runCurrent()
            assertNull(flow.state.value)
            assertEquals(PinChangeOutcome.FAILED, flow.outcome.value)
        }

    @Test
    fun failedVerificationClosesWithFailure() =
        runTest {
            gateway.check = PinCheck.Failed
            val flow = flow()
            flow.type("802613")
            runCurrent()
            assertNull(flow.state.value)
            assertEquals(PinChangeOutcome.FAILED, flow.outcome.value)
        }

    @Test
    fun resetWhileVerifyingDropsTheVerifiedPin() =
        runTest {
            gateway.checkGate = CompletableDeferred()
            val flow = flow()
            flow.type("802613")
            runCurrent()
            flow.reset()
            gateway.checkGate!!.complete(Unit)
            runCurrent()
            assertNull(flow.state.value)
            assertFalse(gateway.verified)
        }
}
