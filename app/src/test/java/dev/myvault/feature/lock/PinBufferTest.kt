package dev.myvault.feature.lock

import dev.myvault.core.security.digits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinBufferTest {
    private fun buffer(digits: String) = PinBuffer().apply { digits.forEach { append(it - '0') } }

    @Test
    fun collectsSixDigitsAndIgnoresExtraKeys() {
        val buffer = buffer("8026131")
        assertTrue(buffer.isComplete)
        assertEquals(6, buffer.count)
        assertEquals("802613", buffer.takePin().digits())
    }

    @Test
    fun takePinWipesTheBuffer() {
        val buffer = buffer("802613")
        buffer.takePin()
        assertEquals(0, buffer.count)
        assertFalse(buffer.isComplete)
    }

    @Test
    fun removeLastAndWipe() {
        val buffer = buffer("12")
        buffer.removeLast()
        assertEquals(1, buffer.count)
        buffer.wipe()
        assertEquals(0, buffer.count)
        buffer.removeLast()
        assertEquals(0, buffer.count)
    }

    @Test
    fun matchesComparesCompleteEntries() {
        assertTrue(buffer("802613").matches(buffer("802613")))
        assertFalse(buffer("802613").matches(buffer("802614")))
        assertFalse(buffer("80261").matches(buffer("80261")))
    }
}
