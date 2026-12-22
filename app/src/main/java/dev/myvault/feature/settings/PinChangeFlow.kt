package dev.myvault.feature.settings

import dev.myvault.core.security.Pin
import dev.myvault.core.session.PinChangeGateway
import dev.myvault.core.session.PinChangeResult
import dev.myvault.core.session.PinCheck
import dev.myvault.feature.lock.PinBuffer
import dev.myvault.feature.lock.lockoutCountdown
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PinChangeStep { CURRENT, NEW, CONFIRM, CHANGING }

enum class PinChangeError { WRONG_PIN, SAME_PIN, MISMATCH }

enum class PinChangeOutcome { CHANGED, FAILED }

data class PinChangeState(
    val step: PinChangeStep = PinChangeStep.CURRENT,
    val filledDigits: Int = 0,
    val pinLength: Int = Pin.LENGTH,
    /** Current PIN derivation (~3 s) in progress. */
    val verifying: Boolean = false,
    val error: PinChangeError? = null,
    val lockoutSeconds: Long = 0,
) {
    val keypadEnabled: Boolean
        get() = !verifying && step != PinChangeStep.CHANGING && lockoutSeconds == 0L

    /** The slot re-seal cannot be abandoned half-way: back and cancel wait for it. */
    val canCancel: Boolean get() = !verifying && step != PinChangeStep.CHANGING
}

/**
 * PIN change (ADR 0019, D3): current PIN (attempt limiter) → new PIN →
 * confirmation → re-seal (~6 s). Typed digits stay in wiped [PinBuffer]s;
 * the state only carries counts. A new PIN equal to the current one is
 * refused at the new-PIN step and again by the gateway. The re-seal runs in
 * the application scope (gateway), so closing the screen does not stop it.
 */
class PinChangeFlow(
    private val gateway: PinChangeGateway,
    private val scope: CoroutineScope,
) {
    private val current = PinBuffer()
    private val fresh = PinBuffer()
    private val confirmation = PinBuffer()

    private val mutableState = MutableStateFlow<PinChangeState?>(null)

    /** `null` while closed. */
    val state: StateFlow<PinChangeState?> = mutableState.asStateFlow()

    private val mutableOutcome = MutableStateFlow<PinChangeOutcome?>(null)
    val outcome: StateFlow<PinChangeOutcome?> = mutableOutcome.asStateFlow()

    private var countdown: Job? = null

    fun open() {
        if (mutableState.value != null) return
        wipeAll()
        mutableState.value = PinChangeState()
    }

    fun onDigit(digit: Int) {
        val state = mutableState.value ?: return
        if (!state.keypadEnabled) return
        val buffer = bufferFor(state.step) ?: return
        buffer.append(digit)
        update { it.copy(filledDigits = buffer.count, error = null) }
        if (buffer.isComplete) complete(state.step)
    }

    fun onBackspace() {
        val state = mutableState.value ?: return
        if (!state.keypadEnabled) return
        val buffer = bufferFor(state.step) ?: return
        buffer.removeLast()
        update { it.copy(filledDigits = buffer.count) }
    }

    /** System back: confirmation returns to the new PIN; other steps close. Ignored while working. */
    fun onBack() {
        val state = mutableState.value ?: return
        if (!state.canCancel) return
        if (state.step == PinChangeStep.CONFIRM) {
            fresh.wipe()
            confirmation.wipe()
            update { it.copy(step = PinChangeStep.NEW, filledDigits = 0, error = null) }
        } else {
            close()
        }
    }

    fun cancel() {
        if (mutableState.value?.canCancel == false) return
        close()
    }

    fun consumeOutcome() {
        mutableOutcome.value = null
    }

    /** Lock or screen cleared: drops everything typed (a running re-seal continues in the gateway). */
    fun reset() {
        close()
        mutableOutcome.value = null
    }

    private fun bufferFor(step: PinChangeStep): PinBuffer? =
        when (step) {
            PinChangeStep.CURRENT -> current
            PinChangeStep.NEW -> fresh
            PinChangeStep.CONFIRM -> confirmation
            PinChangeStep.CHANGING -> null
        }

    private fun complete(step: PinChangeStep) {
        when (step) {
            PinChangeStep.CURRENT -> verifyCurrent()
            PinChangeStep.NEW -> acceptNew()
            PinChangeStep.CONFIRM -> confirm()
            PinChangeStep.CHANGING -> Unit
        }
    }

    private fun verifyCurrent() {
        val pin = current.takePin()
        update { it.copy(verifying = true, filledDigits = 0) }
        scope.launch {
            val check = gateway.verifyCurrentPin(pin)
            if (mutableState.value == null) {
                if (check == PinCheck.Verified) gateway.cancelPinChange()
                return@launch
            }
            update { it.copy(verifying = false) }
            when (check) {
                PinCheck.Verified -> {
                    update { it.copy(step = PinChangeStep.NEW, error = null) }
                }

                is PinCheck.WrongPin -> {
                    update { it.copy(error = PinChangeError.WRONG_PIN) }
                    startCountdown(check.lockoutMs)
                }

                is PinCheck.Throttled -> {
                    startCountdown(check.remainingMs)
                }

                PinCheck.Failed -> {
                    finish(PinChangeOutcome.FAILED)
                }
            }
        }
    }

    private fun acceptNew() {
        val candidate = fresh.copyPin()
        val same =
            try {
                gateway.isCurrentPin(candidate)
            } finally {
                candidate.wipe()
            }
        if (same) {
            fresh.wipe()
            update { it.copy(filledDigits = 0, error = PinChangeError.SAME_PIN) }
        } else {
            update { it.copy(step = PinChangeStep.CONFIRM, filledDigits = 0, error = null) }
        }
    }

    private fun confirm() {
        if (!fresh.matches(confirmation)) {
            fresh.wipe()
            confirmation.wipe()
            update { it.copy(step = PinChangeStep.NEW, filledDigits = 0, error = PinChangeError.MISMATCH) }
            return
        }
        val pin = fresh.takePin()
        confirmation.wipe()
        update { it.copy(step = PinChangeStep.CHANGING, filledDigits = 0, error = null) }
        scope.launch {
            val result = gateway.changePin(pin)
            if (mutableState.value == null) return@launch
            when (result) {
                PinChangeResult.CHANGED -> {
                    finish(PinChangeOutcome.CHANGED)
                }

                PinChangeResult.SAME_PIN -> {
                    update { it.copy(step = PinChangeStep.NEW, error = PinChangeError.SAME_PIN) }
                }

                PinChangeResult.NOT_VERIFIED, PinChangeResult.FAILED -> {
                    finish(PinChangeOutcome.FAILED)
                }
            }
        }
    }

    private fun startCountdown(durationMs: Long) {
        countdown?.cancel()
        if (durationMs <= 0) return
        countdown =
            scope.launch {
                lockoutCountdown(durationMs).collect { seconds -> update { it.copy(lockoutSeconds = seconds) } }
            }
    }

    private fun finish(outcome: PinChangeOutcome) {
        close()
        mutableOutcome.value = outcome
    }

    private fun close() {
        wipeAll()
        countdown?.cancel()
        countdown = null
        gateway.cancelPinChange()
        mutableState.value = null
    }

    private fun wipeAll() {
        current.wipe()
        fresh.wipe()
        confirmation.wipe()
    }

    private fun update(transform: (PinChangeState) -> PinChangeState) {
        mutableState.update { it?.let(transform) }
    }
}
