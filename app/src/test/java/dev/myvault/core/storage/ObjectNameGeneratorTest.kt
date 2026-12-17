package dev.myvault.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ObjectNameGeneratorTest {
    private val generator = ObjectNameGenerator()

    @Test
    fun namesAre128BitLowerHex() {
        repeat(100) { assertTrue(ObjectNameGenerator.NAME_PATTERN.matches(generator.next())) }
        assertEquals(32, generator.next().length)
    }

    @Test
    fun namesDoNotRepeat() {
        val names = List(10_000) { generator.next() }
        assertEquals(names.size, names.toSet().size)
    }
}
