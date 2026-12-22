package dev.myvault.data.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoBudgetTest {
    @Test
    fun budgetUsesMemoryClassAndCeiling() {
        assertEquals(128L * 1024 * 1024 / 10, PhotoBudget(128).bytes)
        assertEquals(32L * 1024 * 1024, PhotoBudget(384).bytes)
    }

    @Test
    fun smallImagesAreNotUpscaled() {
        assertEquals(120 to 80, PhotoBudget(384).size(120, 80))
    }

    @Test
    fun everyAspectRatioFitsPixelAndSideBudgets() {
        for (memory in listOf(1, 64, 128, 384, 1024)) {
            val budget = PhotoBudget(memory)
            for (width in listOf(1, 17, 512, 4096, 12000, Int.MAX_VALUE)) {
                for (height in listOf(1, 9, 1080, 4096, 8000, Int.MAX_VALUE)) {
                    val (w, h) = budget.size(width, height)
                    assertTrue(w in 1..minOf(width, 4096))
                    assertTrue(h in 1..minOf(height, 4096))
                    assertTrue(w.toLong() * h * 4 <= budget.bytes)
                }
            }
        }
    }
}
