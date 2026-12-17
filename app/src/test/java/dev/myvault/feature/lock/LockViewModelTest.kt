package dev.myvault.feature.lock

import dev.myvault.core.designsystem.component.PinInputDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockViewModelTest {
    private val viewModel = LockViewModel()

    @Test
    fun startsEmptyWithSixDigitPin() {
        assertEquals(0, viewModel.uiState.value.filledDigits)
        assertEquals(6, viewModel.uiState.value.pinLength)
        assertEquals(PinInputDefaults.PIN_LENGTH, viewModel.uiState.value.pinLength)
    }

    @Test
    fun countsDigitsUntilComplete() {
        repeat(PinInputDefaults.PIN_LENGTH - 1) { index ->
            assertFalse(viewModel.onDigitEntered())
            assertEquals(index + 1, viewModel.uiState.value.filledDigits)
        }
        assertTrue(viewModel.onDigitEntered())
    }

    @Test
    fun completeEntryResetsState() {
        repeat(PinInputDefaults.PIN_LENGTH) { viewModel.onDigitEntered() }
        assertEquals(0, viewModel.uiState.value.filledDigits)
    }

    @Test
    fun backspaceRemovesOneDigit() {
        viewModel.onDigitEntered()
        viewModel.onDigitEntered()
        viewModel.onBackspace()
        assertEquals(1, viewModel.uiState.value.filledDigits)
    }

    @Test
    fun backspaceOnEmptyEntryStaysAtZero() {
        viewModel.onBackspace()
        assertEquals(0, viewModel.uiState.value.filledDigits)
    }

    @Test
    fun backspaceDelaysCompletion() {
        repeat(PinInputDefaults.PIN_LENGTH - 1) { viewModel.onDigitEntered() }
        viewModel.onBackspace()
        assertFalse(viewModel.onDigitEntered())
        assertTrue(viewModel.onDigitEntered())
    }
}
