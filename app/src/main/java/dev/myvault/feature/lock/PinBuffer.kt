package dev.myvault.feature.lock

import dev.myvault.core.security.Pin

/**
 * Digits typed on the keypad, kept in a [CharArray] that is wiped after use.
 * UI state only ever sees [count].
 */
class PinBuffer {
    private val digits = CharArray(Pin.LENGTH)

    var count: Int = 0
        private set

    val isComplete: Boolean get() = count == Pin.LENGTH

    /** Appends [digit] (0–9); ignored when full. */
    fun append(digit: Int) {
        require(digit in 0..9) { "Not a digit" }
        if (isComplete) return
        digits[count++] = '0' + digit
    }

    fun removeLast() {
        if (count == 0) return
        digits[--count] = '\u0000'
    }

    /** Copies the complete entry into a [Pin] and wipes the buffer. */
    fun takePin(): Pin {
        check(isComplete) { "PIN incomplete" }
        return try {
            Pin.of(digits)
        } finally {
            wipe()
        }
    }

    /** Copies the complete entry into a [Pin] and keeps the buffer (PIN change, ADR 0019). */
    fun copyPin(): Pin {
        check(isComplete) { "PIN incomplete" }
        return Pin.of(digits)
    }

    /** Constant-time comparison of two complete entries. */
    fun matches(other: PinBuffer): Boolean {
        if (!isComplete || !other.isComplete) return false
        var difference = 0
        for (index in digits.indices) difference = difference or (digits[index].code xor other.digits[index].code)
        return difference == 0
    }

    fun wipe() {
        digits.fill('\u0000')
        count = 0
    }
}
