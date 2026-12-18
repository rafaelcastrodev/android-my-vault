package dev.myvault.data.thumbnail

import org.junit.Assert.assertEquals
import org.junit.Test

/** ADR 0013, D3: 15% of the memory class, at most 48 MiB. */
class MemoryCachePolicyTest {
    private val mib = 1024L * 1024

    @Test
    fun fifteenPercentOfTheMemoryClassUpToTheCap() {
        assertEquals((128 * mib * 15) / 100, VaultImageLoader.memoryCacheBytes(128))
        assertEquals((256 * mib * 15) / 100, VaultImageLoader.memoryCacheBytes(256))
        assertEquals(48 * mib, VaultImageLoader.memoryCacheBytes(512))
        assertEquals(48 * mib, VaultImageLoader.memoryCacheBytes(4096))
    }
}
