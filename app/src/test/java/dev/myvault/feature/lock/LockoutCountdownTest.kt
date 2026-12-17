package dev.myvault.feature.lock

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LockoutCountdownTest {
    @Test
    fun emitsRemainingSecondsOnSecondBoundaries() =
        runTest {
            assertEquals(listOf(3L, 2L, 1L, 0L), lockoutCountdown(2_500).toList())
            assertEquals(2_500L, currentTime)
        }

    @Test
    fun zeroDurationEmitsOnlyZero() =
        runTest {
            assertEquals(listOf(0L), lockoutCountdown(0).toList())
        }

    @Test
    fun formatsMinutesAndSeconds() {
        assertEquals("0:30", formatLockout(30))
        assertEquals("1:00", formatLockout(60))
        assertEquals("60:00", formatLockout(3_600))
    }
}
