package dev.myvault.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinTest {
    @Test
    fun acceptsExactlySixAsciiDigits() {
        assertTrue(Pin.isValid("000000".toCharArray()))
        assertTrue(Pin.isValid("987654".toCharArray()))
        listOf("", "12345", "1234567", "12345a", "١٢٣٤٥٦", "12 456").forEach {
            assertFalse(it, Pin.isValid(it.toCharArray()))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidInput() {
        Pin.of("12345".toCharArray())
    }

    @Test
    fun copiesInputAndWipes() {
        val input = "135790".toCharArray()
        val pin = Pin.of(input)
        input.fill('0')
        assertEquals("135790", String(pin.chars()))
        val held = pin.chars()
        pin.wipe()
        assertTrue(held.all { it == '\u0000' })
        assertTrue(runCatching { pin.chars() }.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun toStringHidesDigits() {
        assertEquals("Pin(******)", pin("246810").toString())
    }
}
