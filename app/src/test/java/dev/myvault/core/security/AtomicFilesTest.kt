package dev.myvault.core.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AtomicFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun replacesTargetAndLeavesNoTemporary() {
        val target = File(folder.root, "keys/slot")
        AtomicFiles.write(target, byteArrayOf(1)) {}
        AtomicFiles.write(target, byteArrayOf(2, 3)) { assertArrayEquals(byteArrayOf(2, 3), it.readBytes()) }
        assertArrayEquals(byteArrayOf(2, 3), target.readBytes())
        assertEquals(listOf("slot"), target.parentFile!!.list()!!.toList())
    }

    @Test
    fun failedValidationKeepsPreviousContent() {
        val target = File(folder.root, "slot")
        AtomicFiles.write(target, byteArrayOf(1)) {}
        val result = runCatching { AtomicFiles.write(target, byteArrayOf(9)) { error("invalid") } }
        assertTrue(result.isFailure)
        assertArrayEquals(byteArrayOf(1), target.readBytes())
        assertEquals(listOf("slot"), folder.root.list()!!.toList())
    }
}
