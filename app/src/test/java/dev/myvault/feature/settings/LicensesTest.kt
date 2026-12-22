package dev.myvault.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class LicensesTest {
    @Test
    fun componentListDropsTheBuildHeader() {
        val raw = "# header\n#\n\na:b — Apache License 2.0\nc:d — BSD\n"
        assertEquals("a:b — Apache License 2.0\nc:d — BSD", componentList(raw))
    }
}
