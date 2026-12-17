package dev.myvault.core.security

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PinAttemptLimiterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = FakeBootClock()
    private val file by lazy { File(folder.root, "keys/${PinAttemptLimiter.FILE_NAME}") }

    private fun newLimiter() = PinAttemptLimiter(file, clock, UnconfinedTestDispatcher())

    private suspend fun PinAttemptLimiter.fail(): PinAttemptLimiter.Outcome<Unit> =
        attempt {
            throw VaultKeyException.InvalidPin()
        }

    private suspend fun PinAttemptLimiter.succeed(): PinAttemptLimiter.Outcome<String> = attempt { "keys" }

    private fun stored(): PinAttemptRecord? = PinAttemptFormat.decode(file.readBytes())

    @Test
    fun policyMatchesAdr() {
        (0..4).forEach { assertEquals(0L, PinAttemptPolicy.delayAfterMs(it)) }
        assertEquals(30_000L, PinAttemptPolicy.delayAfterMs(5))
        assertEquals(60_000L, PinAttemptPolicy.delayAfterMs(6))
        assertEquals(120_000L, PinAttemptPolicy.delayAfterMs(7))
        assertEquals(1_920_000L, PinAttemptPolicy.delayAfterMs(11))
        assertEquals(3_600_000L, PinAttemptPolicy.delayAfterMs(12))
        assertEquals(3_600_000L, PinAttemptPolicy.delayAfterMs(100))
        assertEquals(3_600_000L, PinAttemptPolicy.delayAfterMs(Int.MAX_VALUE))
    }

    @Test
    fun formatRoundTripsAndRejectsMalformedBytes() {
        val record = PinAttemptRecord(failures = 7, bootCount = 42, lastFailureElapsedMs = 123_456_789L)
        val bytes = PinAttemptFormat.encode(record)
        assertEquals(PinAttemptFormat.SIZE, bytes.size)
        assertEquals(record, PinAttemptFormat.decode(bytes))
        assertNull(PinAttemptFormat.decode(bytes.copyOf(bytes.size - 1)))
        assertNull(PinAttemptFormat.decode(bytes + 0))
        assertNull(PinAttemptFormat.decode(bytes.copyOf().also { it[0] = 'X'.code.toByte() }))
        assertNull(PinAttemptFormat.decode(bytes.copyOf().also { it[4] = 2 }))
        assertNull(PinAttemptFormat.decode(PinAttemptFormat.encode(record.copy(failures = -1))))
    }

    @Test
    fun freeErrorsThenThirtySecondsAfterTheFifth() =
        runTest {
            val limiter = newLimiter()
            repeat(4) { index ->
                val outcome = limiter.fail()
                assertEquals(PinAttemptLimiter.Outcome.WrongPin(index + 1, 0), outcome)
            }
            assertEquals(0L, limiter.remainingLockoutMs())
            assertEquals(PinAttemptLimiter.Outcome.WrongPin(5, 30_000), limiter.fail())
            assertEquals(30_000L, limiter.remainingLockoutMs())
            clock.elapsedMs += 10_000
            assertEquals(20_000L, limiter.remainingLockoutMs())
        }

    @Test
    fun throttledAttemptDoesNotVerifyNorCount() =
        runTest {
            val limiter = newLimiter()
            repeat(5) { limiter.fail() }
            var verified = false
            val outcome = limiter.attempt { verified = true }
            assertEquals(PinAttemptLimiter.Outcome.Throttled(30_000), outcome)
            assertFalse(verified)
            assertEquals(5, stored()!!.failures)

            clock.elapsedMs += 30_000
            assertEquals(PinAttemptLimiter.Outcome.WrongPin(6, 60_000), limiter.fail())
        }

    @Test
    fun successResetsTheCount() =
        runTest {
            val limiter = newLimiter()
            repeat(5) { limiter.fail() }
            clock.elapsedMs += 30_000
            assertEquals(PinAttemptLimiter.Outcome.Success("keys"), limiter.succeed())
            assertEquals(0, stored()!!.failures)
            assertEquals(0L, limiter.remainingLockoutMs())
            assertEquals(PinAttemptLimiter.Outcome.WrongPin(1, 0), limiter.fail())
        }

    @Test
    fun biometricSuccessResetsTheCount() =
        runTest {
            val limiter = newLimiter()
            repeat(6) { limiter.fail() }
            limiter.recordSuccess()
            assertEquals(0L, limiter.remainingLockoutMs())
            assertEquals(0, stored()!!.failures)
        }

    @Test
    fun otherErrorsUndoTheIncrement() =
        runTest {
            val limiter = newLimiter()
            repeat(3) { limiter.fail() }
            val failure = runCatching { limiter.attempt { throw VaultKeyException.KeystoreFailure() } }
            assertTrue(failure.exceptionOrNull() is VaultKeyException.KeystoreFailure)
            assertEquals(3, stored()!!.failures)
            val io = runCatching { limiter.attempt { throw IOException("disk") } }
            assertTrue(io.exceptionOrNull() is IOException)
            assertEquals(3, stored()!!.failures)
        }

    @Test
    fun countIsPersistedBeforeVerificationSoProcessDeathCountsTheAttempt() =
        runTest {
            val limiter = newLimiter()
            repeat(4) { limiter.fail() }
            val verifying = CompletableDeferred<Unit>()
            val never = CompletableDeferred<Unit>()
            // The 5th attempt starts the (slow) verification and the process dies before it returns.
            backgroundScope.async(UnconfinedTestDispatcher(testScheduler)) {
                limiter.attempt {
                    verifying.complete(Unit)
                    never.await()
                }
            }
            verifying.await()
            assertEquals(5, stored()!!.failures)

            // A new process reads the state: the attempt counted and the delay applies.
            val restarted = newLimiter()
            assertEquals(30_000L, restarted.remainingLockoutMs())
            assertTrue(restarted.succeed() is PinAttemptLimiter.Outcome.Throttled)
        }

    @Test
    fun cancellationKeepsTheIncrement() =
        runTest {
            val limiter = newLimiter()
            val verifying = CompletableDeferred<Unit>()
            val attempt =
                backgroundScope.async(UnconfinedTestDispatcher(testScheduler)) {
                    limiter.attempt {
                        verifying.complete(Unit)
                        CompletableDeferred<Unit>().await()
                    }
                }
            verifying.await()
            attempt.cancel()
            assertEquals(1, stored()!!.failures)
        }

    @Test
    fun rebootRestartsTheFullDelayOnce() =
        runTest {
            val limiter = newLimiter()
            repeat(5) { limiter.fail() }
            clock.elapsedMs += 25_000
            assertEquals(5_000L, limiter.remainingLockoutMs())

            // Reboot: elapsedRealtime restarts and the boot count changes.
            clock.boot = 2
            clock.elapsedMs = 8_000
            val afterBoot = newLimiter()
            assertEquals(30_000L, afterBoot.remainingLockoutMs())
            clock.elapsedMs += 10_000
            // Rebased once and persisted: later reads count down instead of restarting.
            assertEquals(20_000L, newLimiter().remainingLockoutMs())
            assertEquals(2, stored()!!.bootCount)
        }

    @Test
    fun clockGoingBackwardsWithoutBootCountRestartsTheDelay() =
        runTest {
            clock.boot = null
            val limiter = newLimiter()
            repeat(5) { limiter.fail() }
            clock.elapsedMs = 1_000
            assertEquals(30_000L, newLimiter().remainingLockoutMs())
        }

    @Test
    fun corruptedStateFailsClosedWithTheFirstDelay() =
        runTest {
            file.parentFile!!.mkdirs()
            file.writeBytes(byteArrayOf(1, 2, 3))
            val limiter = newLimiter()
            assertEquals(30_000L, limiter.remainingLockoutMs())
            assertEquals(PinAttemptPolicy.FREE_FAILURES + 1, stored()!!.failures)
        }

    @Test
    fun stateFileHoldsNoPinMaterial() =
        runTest {
            val limiter = newLimiter()
            limiter.fail()
            assertEquals(PinAttemptFormat.SIZE.toLong(), file.length())
            assertEquals(listOf(PinAttemptLimiter.FILE_NAME), file.parentFile!!.list()!!.toList())
        }

    @Test
    fun clearRemovesTheState() =
        runTest {
            val limiter = newLimiter()
            repeat(5) { limiter.fail() }
            limiter.clear()
            assertFalse(file.exists())
            assertEquals(0L, limiter.remainingLockoutMs())
        }
}
