package dev.myvault.core.security

/**
 * App PIN: exactly [LENGTH] ASCII digits (ADR 0003). Kept as a [CharArray]
 * so it can be wiped; never converted to a `String`, logged or persisted.
 * [toString] does not reveal the digits.
 */
class Pin private constructor(
    private val digits: CharArray,
) : AutoCloseable {
    private var wiped = false

    internal fun chars(): CharArray {
        check(!wiped) { "PIN already wiped" }
        return digits
    }

    /** Overwrites the digits (best effort: the runtime may hold other copies). */
    fun wipe() {
        digits.fill('\u0000')
        wiped = true
    }

    override fun close() = wipe()

    override fun toString(): String = "Pin(******)"

    companion object {
        const val LENGTH = 6

        /** Copies [input]; the caller wipes its own array. */
        fun of(input: CharArray): Pin {
            require(isValid(input)) { "Invalid PIN" }
            return Pin(input.copyOf())
        }

        fun isValid(input: CharArray): Boolean = input.size == LENGTH && input.all { it in '0'..'9' }
    }
}
