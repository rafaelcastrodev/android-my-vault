package dev.myvault.core.session

import dev.myvault.core.security.FakeBootClock
import dev.myvault.domain.model.AutoLockTimeout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Auto-lock policy and controller (ADR 0019, D1) with an injected boot clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoLockTest {
    private class FakeScreenOff : ScreenOffSignal {
        var callback: (() -> Unit)? = null
        var registrations = 0
        override val registered: Boolean get() = callback != null

        override fun register(onScreenOff: () -> Unit) {
            registrations++
            callback = onScreenOff
        }

        override fun unregister() {
            callback = null
        }

        fun turnOff() = callback?.invoke()
    }

    private val clock = FakeBootClock(elapsedMs = 10_000, boot = 7)
    private val screen = FakeScreenOff()
    private var timeout = AutoLockTimeout.MINUTE_1
    private var unlocked = true
    private var locks = 0

    private fun TestScope.autoLock() =
        AutoLock(
            clock = clock,
            timeout = { timeout },
            isUnlocked = { unlocked },
            lock = {
                locks++
                unlocked = false
            },
            screenOff = screen,
            scope = backgroundScope,
            timerDispatcher = StandardTestDispatcher(testScheduler),
        )

    // region Policy

    @Test
    fun immediateLocksAtOnce() {
        assertEquals(
            AutoLockPolicy.OnStop.LockNow,
            AutoLockPolicy.onStop(AutoLockTimeout.IMMEDIATE, interactive = true, nowMs = 0, bootCount = 1),
        )
    }

    @Test
    fun screenOffAtStopLocksWhateverTheTimeout() {
        AutoLockTimeout.entries.forEach { timeout ->
            assertEquals(
                AutoLockPolicy.OnStop.LockNow,
                AutoLockPolicy.onStop(timeout, interactive = false, nowMs = 0, bootCount = 1),
            )
        }
    }

    @Test
    fun gracePeriodEndsAfterTheTimeout() {
        val wait = AutoLockPolicy.onStop(AutoLockTimeout.SECONDS_30, true, nowMs = 5_000, bootCount = 3)
        val deadline = (wait as AutoLockPolicy.OnStop.Wait).deadline
        assertEquals(AutoLockPolicy.Deadline(5_000, 35_000, 3), deadline)
        assertFalse(AutoLockPolicy.expired(deadline, nowMs = 34_999, bootCount = 3))
        assertTrue(AutoLockPolicy.expired(deadline, nowMs = 35_000, bootCount = 3))
    }

    @Test
    fun anotherBootOrABackwardsClockExpires() {
        val deadline = AutoLockPolicy.Deadline(5_000, 305_000, 3)
        assertTrue(AutoLockPolicy.expired(deadline, nowMs = 6_000, bootCount = 4))
        assertTrue(AutoLockPolicy.expired(deadline, nowMs = 6_000, bootCount = null))
        assertTrue(AutoLockPolicy.expired(deadline, nowMs = 4_999, bootCount = 3))
        assertFalse(AutoLockPolicy.expired(deadline, nowMs = 6_000, bootCount = 3))
    }

    // endregion

    @Test
    fun returningWithinTheGracePeriodKeepsTheVaultOpen() =
        runTest {
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            assertNotNull(autoLock.pendingDeadline)
            assertEquals(1, screen.registrations)
            clock.elapsedMs += 59_999
            autoLock.onStart()
            assertEquals(0, locks)
            assertNull(autoLock.pendingDeadline)
            // Still listening: a screen-off queued while frozen may arrive after the return.
            assertTrue(autoLock.listeningForScreenOff)
        }

    @Test
    fun screenOffDeliveredAfterTheReturnStillLocks() =
        runTest {
            timeout = AutoLockTimeout.MINUTES_5
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            clock.elapsedMs += 10_000
            // Frozen process: the broadcast was queued and arrives after onStart.
            autoLock.onStart()
            assertEquals(0, locks)
            screen.turnOff()
            assertEquals(1, locks)
            assertFalse(autoLock.listeningForScreenOff)
        }

    @Test
    fun screenOffWithTheVaultAlreadyLockedOnlyStopsListening() =
        runTest {
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            autoLock.onStart()
            unlocked = false
            screen.turnOff()
            assertEquals(0, locks)
            assertFalse(autoLock.listeningForScreenOff)
        }

    @Test
    fun stopThatLocksStopsListening() =
        runTest {
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            autoLock.onStart()
            assertTrue(autoLock.listeningForScreenOff)
            autoLock.onStop(interactive = false)
            assertEquals(1, locks)
            assertFalse(autoLock.listeningForScreenOff)
        }

    @Test
    fun returningAfterTheDeadlineStopsListening() =
        runTest {
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            clock.elapsedMs += 60_000
            autoLock.onStart()
            assertEquals(1, locks)
            assertFalse(autoLock.listeningForScreenOff)
        }

    @Test
    fun returningAfterTheDeadlineLocksBeforeTheFirstFrame() =
        runTest {
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            // A frozen process never ran the timer; only the clock moved.
            clock.elapsedMs += 60_000
            autoLock.onStart()
            assertEquals(1, locks)
        }

    @Test
    fun rebootBetweenStopAndStartLocks() =
        runTest {
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            clock.boot = 8
            clock.elapsedMs = 1_000
            autoLock.onStart()
            assertEquals(1, locks)
        }

    @Test
    fun immediateTimeoutLocksOnStop() =
        runTest {
            timeout = AutoLockTimeout.IMMEDIATE
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            assertEquals(1, locks)
            assertNull(autoLock.pendingDeadline)
            assertEquals(0, screen.registrations)
        }

    @Test
    fun screenAlreadyOffLocksOnStop() =
        runTest {
            timeout = AutoLockTimeout.MINUTES_5
            autoLock().onStop(interactive = false)
            assertEquals(1, locks)
        }

    @Test
    fun screenTurningOffDuringTheGracePeriodLocks() =
        runTest {
            timeout = AutoLockTimeout.MINUTES_5
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            screen.turnOff()
            assertEquals(1, locks)
            assertNull(autoLock.pendingDeadline)
            autoLock.onStart()
            assertEquals(1, locks)
        }

    @Test
    fun timerLocksWhenTheProcessKeepsRunning() =
        runTest {
            timeout = AutoLockTimeout.SECONDS_30
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            advanceTimeBy(29_999)
            runCurrent()
            assertEquals(0, locks)
            advanceTimeBy(2)
            runCurrent()
            assertEquals(1, locks)
            assertNull(screen.callback)
            autoLock.onStart()
            assertEquals(1, locks)
        }

    @Test
    fun returningCancelsTheTimer() =
        runTest {
            timeout = AutoLockTimeout.SECONDS_30
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            autoLock.onStart()
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(0, locks)
        }

    @Test
    fun lockedVaultIsLockedAgainOnStop() =
        runTest {
            unlocked = false
            val autoLock = autoLock()
            autoLock.onStop(interactive = true)
            assertEquals(1, locks)
            assertNull(autoLock.pendingDeadline)
        }

    @Test
    fun changingTheTimeoutAppliesToTheNextStop() =
        runTest {
            val autoLock = autoLock()
            timeout = AutoLockTimeout.MINUTES_5
            autoLock.onStop(interactive = true)
            assertEquals(clock.elapsedMs + 300_000, autoLock.pendingDeadline!!.lockAtMs)
        }
}
