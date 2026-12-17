package dev.myvault.core.storage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveObjectNamesTest {
    private val names = ActiveObjectNames()

    @Test
    fun acquireIsExclusiveUntilReleased() {
        assertTrue(names.acquire("a"))
        assertFalse(names.acquire("a"))
        assertTrue(names.isActive("a"))
        names.release("a")
        assertFalse(names.isActive("a"))
        assertTrue(names.acquire("a"))
    }

    @Test
    fun scanProtectsNamesActiveAtItsStartEvenAfterRelease() {
        names.acquire("before")
        names.acquire("released-before")
        names.release("released-before")
        names.beginScan().use { scan ->
            names.release("before")
            assertTrue(scan.isProtected("before"))
            // Released before the scan: its transaction committed, the database already shows it.
            assertFalse(scan.isProtected("released-before"))
        }
    }

    @Test
    fun scanProtectsNamesAcquiredWhileItRuns() {
        names.beginScan().use { scan ->
            assertFalse(scan.isProtected("during"))
            names.acquire("during")
            names.release("during")
            assertTrue(scan.isProtected("during"))
        }
        names.beginScan().use { assertFalse(it.isProtected("during")) }
    }

    @Test
    fun closedScanStopsCollecting() {
        val scan = names.beginScan()
        scan.close()
        names.acquire("late")
        names.release("late")
        assertFalse(scan.isProtected("late"))
    }
}
