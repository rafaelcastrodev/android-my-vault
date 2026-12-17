package dev.myvault.core.storage

import dev.myvault.core.crypto.assertThrowsType
import org.junit.Assert.assertEquals
import org.junit.Test

class SpacePolicyTest {
    private val reserve = SpacePolicy.DEFAULT_RESERVE_BYTES

    @Test
    fun reserveIs64MiB() {
        assertEquals(64L * 1024 * 1024, reserve)
    }

    @Test
    fun enoughFreeSpaceNeedsNoAllocation() {
        val probe = FakeSpaceProbe(free = 1000 + reserve, allocatable = 0)
        SpacePolicy(probe).ensureSpace(1000)
        assertEquals(emptyList<Long>(), probe.allocations)
    }

    @Test
    fun fitsOnlyWithOtherAppsCacheAllocatesEstimatePlusReserve() {
        val probe = FakeSpaceProbe(free = 999 + reserve, allocatable = 1000 + reserve)
        SpacePolicy(probe).ensureSpace(1000)
        assertEquals(listOf(1000 + reserve), probe.allocations)
    }

    @Test
    fun notAllocatableIsStorageFullWithoutAllocating() {
        val probe = FakeSpaceProbe(free = 0, allocatable = 999 + reserve)
        assertThrowsType<StorageException.StorageFull> { SpacePolicy(probe).ensureSpace(1000) }
        assertEquals(emptyList<Long>(), probe.allocations)
    }

    @Test
    fun failedAllocationIsStorageFull() {
        val probe = FakeSpaceProbe(free = 0, allocatable = Long.MAX_VALUE, allocateFails = true)
        assertThrowsType<StorageException.StorageFull> { SpacePolicy(probe).ensureSpace(1) }
    }

    @Test
    fun unknownSizeChecksOnlyTheReserve() {
        SpacePolicy(FakeSpaceProbe(free = reserve, allocatable = 0)).ensureSpace(null)
        assertThrowsType<StorageException.StorageFull> {
            SpacePolicy(FakeSpaceProbe(free = reserve - 1, allocatable = reserve - 1)).ensureSpace(null)
        }
    }

    @Test
    fun hugeEstimateSaturatesInsteadOfOverflowing() {
        val probe = FakeSpaceProbe(free = Long.MAX_VALUE - 1, allocatable = Long.MAX_VALUE - 1)
        assertThrowsType<StorageException.StorageFull> { SpacePolicy(probe).ensureSpace(Long.MAX_VALUE - 10) }
    }

    @Test
    fun volumeQueryFailureIsIo() {
        assertThrowsType<StorageException.Io> { SpacePolicy(FakeSpaceProbe(queryFails = true)).ensureSpace(1) }
    }
}
