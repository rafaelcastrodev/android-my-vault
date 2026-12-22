package dev.myvault.core.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UnlockMaintenanceTest {
    private val unlocked = MutableStateFlow(false)
    private val generations = MutableStateFlow(0L)
    private var runs = 0
    private var cancelled = 0

    private fun unlock() {
        unlocked.value = true
    }

    private fun lock() {
        generations.value += 1
        unlocked.value = false
    }

    private fun TestScope.maintenance(
        everyUnlock: Boolean = false,
        task: suspend () -> Boolean,
    ): UnlockMaintenance =
        UnlockMaintenance(unlocked, generations, backgroundScope, StandardTestDispatcher(testScheduler), everyUnlock) {
            runs++
            try {
                task()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled++
                throw e
            }
        }.also { it.start() }

    @Test
    fun runsOnceAfterTheFirstUnlock() =
        runTest {
            val maintenance = maintenance { true }
            runCurrent()
            assertEquals(0, runs)
            unlock()
            runCurrent()
            assertEquals(1, runs)
            assertTrue(maintenance.isDone)
            lock()
            runCurrent()
            unlock()
            runCurrent()
            assertEquals(1, runs)
        }

    @Test
    fun everyUnlockModeRunsAtEachUnlock() =
        runTest {
            val maintenance = maintenance(everyUnlock = true) { true }
            runCurrent()
            assertEquals(0, runs)
            repeat(3) {
                unlock()
                runCurrent()
                lock()
                runCurrent()
            }
            assertEquals(3, runs)
            assertEquals(3, maintenance.completedPasses)
            assertFalse(maintenance.isDone)
        }

    @Test
    fun lockCancelsAndNextUnlockResumes() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val maintenance =
                maintenance {
                    if (runs == 1) gate.await()
                    true
                }
            unlock()
            runCurrent()
            assertEquals(1, runs)
            lock()
            runCurrent()
            assertEquals(1, cancelled)
            assertFalse(maintenance.isDone)
            unlock()
            runCurrent()
            assertEquals(2, runs)
            assertTrue(maintenance.isDone)
        }

    @Test
    fun failureIsRetriedAtTheNextUnlock() =
        runTest {
            val maintenance =
                maintenance {
                    if (runs == 1) error("database closed")
                    runs > 2
                }
            unlock()
            runCurrent()
            assertFalse(maintenance.isDone)
            lock()
            unlock()
            runCurrent()
            assertFalse(maintenance.isDone)
            lock()
            unlock()
            runCurrent()
            assertEquals(3, runs)
            assertTrue(maintenance.isDone)
        }

    @Test
    fun conflatedLockAndUnlockStillRestarts() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            maintenance {
                if (runs == 1) gate.await()
                true
            }
            unlock()
            runCurrent()
            // Lock and unlock without the collector observing the locked value.
            generations.value += 1
            runCurrent()
            assertEquals(1, cancelled)
            assertEquals(2, runs)
        }

    @Test
    fun requestedPassRunsAgainAtTheNextUnlock() =
        runTest {
            val maintenance = maintenance { true }
            unlock()
            runCurrent()
            assertEquals(1, runs)
            maintenance.requestPass()
            assertFalse(maintenance.isDone)
            // Not in the current session: the request waits for the next unlock.
            runCurrent()
            assertEquals(1, runs)
            lock()
            unlock()
            runCurrent()
            assertEquals(2, runs)
            assertTrue(maintenance.isDone)
            lock()
            unlock()
            runCurrent()
            assertEquals(2, runs)
        }

    @Test
    fun requestDuringARunningPassIsNotConsumedByIt() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val maintenance =
                maintenance {
                    if (runs == 1) gate.await()
                    true
                }
            unlock()
            runCurrent()
            assertEquals(1, runs)
            maintenance.requestPass()
            gate.complete(Unit)
            runCurrent()
            assertEquals(1, maintenance.completedPasses)
            assertFalse(maintenance.isDone)
            lock()
            unlock()
            runCurrent()
            assertEquals(2, runs)
            assertTrue(maintenance.isDone)
        }
}
