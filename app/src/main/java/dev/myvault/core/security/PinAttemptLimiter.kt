package dev.myvault.core.security

import androidx.annotation.WorkerThread
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Progressive PIN delay (ADR 0009, D4), persisted in `keys/attempts.state`
 * with [AtomicFiles] (write, `fsync`, rename).
 *
 * - The failure is counted and persisted **before** the PIN is verified, so
 *   killing the process during the ~3 s derivation does not give a free
 *   attempt.
 * - Only [VaultKeyException.InvalidPin] keeps the increment; any other error
 *   restores the previous state. Cancellation keeps it, like process death.
 * - A correct PIN or a biometric unlock ([recordSuccess]) resets the count.
 * - Time is `elapsedRealtime`; when the boot count changes (or the clock
 *   went backwards), the current delay restarts in full from now.
 * - An unreadable state file counts as [PinAttemptPolicy.FREE_FAILURES] + 1
 *   failures (first delay, fail closed).
 *
 * One attempt at a time ([Mutex]). All file work runs on [dispatcher].
 */
class PinAttemptLimiter(
    private val file: File,
    private val clock: BootClock,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()

    sealed interface Outcome<out T> {
        data class Success<T>(
            val value: T,
        ) : Outcome<T>

        /** Wrong PIN; [lockoutMs] is the delay now in force (0 if none). */
        data class WrongPin(
            val failures: Int,
            val lockoutMs: Long,
        ) : Outcome<Nothing>

        /** Rejected without verifying: the delay has [remainingMs] left. */
        data class Throttled(
            val remainingMs: Long,
        ) : Outcome<Nothing>
    }

    /** Remaining delay before the next PIN attempt, 0 if none. */
    suspend fun remainingLockoutMs(): Long = mutex.withLock { withContext(dispatcher) { remaining(current()) } }

    /**
     * Runs [verify] as one counted attempt. [verify] throws
     * [VaultKeyException.InvalidPin] for a wrong PIN.
     */
    suspend fun <T> attempt(verify: suspend () -> T): Outcome<T> =
        mutex.withLock {
            val before = withContext(dispatcher) { current() }
            val remaining = remaining(before)
            if (remaining > 0) return@withLock Outcome.Throttled(remaining)

            val started =
                PinAttemptRecord(
                    failures = saturatingIncrement(before.failures),
                    bootCount = clock.bootCount() ?: PinAttemptRecord.NO_BOOT_COUNT,
                    lastFailureElapsedMs = clock.elapsedRealtimeMs(),
                )
            withContext(dispatcher) { write(started) }

            val value =
                try {
                    verify()
                } catch (_: VaultKeyException.InvalidPin) {
                    // Restart the delay from the end of the derivation.
                    val failed = started.copy(lastFailureElapsedMs = clock.elapsedRealtimeMs())
                    withContext(NonCancellable + dispatcher) { write(failed) }
                    return@withLock Outcome.WrongPin(failed.failures, PinAttemptPolicy.delayAfterMs(failed.failures))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    withContext(NonCancellable + dispatcher) { write(before) }
                    throw e
                }
            withContext(NonCancellable + dispatcher) { reset() }
            Outcome.Success(value)
        }

    /** Biometric unlock succeeded: clears the count. */
    suspend fun recordSuccess() = mutex.withLock { withContext(NonCancellable + dispatcher) { reset() } }

    /** Removes the state (first access starts from zero). */
    suspend fun clear() = mutex.withLock { withContext(NonCancellable + dispatcher) { file.delete() } }

    /**
     * Reads the state. A different boot (or a clock that went backwards)
     * rebases the last failure to now and persists it, so the delay restarts
     * in full once and not at every read.
     */
    @WorkerThread
    private fun current(): PinAttemptRecord {
        val stored = read()
        val bootCount = clock.bootCount() ?: PinAttemptRecord.NO_BOOT_COUNT
        val now = clock.elapsedRealtimeMs()
        if (stored.failures == 0) return stored
        if (stored.bootCount == bootCount && stored.lastFailureElapsedMs <= now) return stored
        val rebased = stored.copy(bootCount = bootCount, lastFailureElapsedMs = now)
        write(rebased)
        return rebased
    }

    @WorkerThread
    private fun read(): PinAttemptRecord {
        if (!file.exists()) return PinAttemptRecord.EMPTY
        val decoded =
            try {
                if (file.length() == PinAttemptFormat.SIZE.toLong()) PinAttemptFormat.decode(file.readBytes()) else null
            } catch (_: IOException) {
                null
            }
        return decoded ?: PinAttemptRecord(
            failures = PinAttemptPolicy.FREE_FAILURES + 1,
            // Forces a rebase to now in current().
            bootCount = Int.MIN_VALUE,
            lastFailureElapsedMs = 0,
        )
    }

    private fun remaining(record: PinAttemptRecord): Long {
        val delay = PinAttemptPolicy.delayAfterMs(record.failures)
        if (delay == 0L) return 0
        val elapsed = clock.elapsedRealtimeMs() - record.lastFailureElapsedMs
        return (delay - elapsed).coerceIn(0, delay)
    }

    @WorkerThread
    private fun reset() {
        if (!file.exists()) return
        write(PinAttemptRecord.EMPTY)
    }

    @WorkerThread
    private fun write(record: PinAttemptRecord) {
        val bytes = PinAttemptFormat.encode(record)
        AtomicFiles.write(file, bytes) { written ->
            check(PinAttemptFormat.decode(written.readBytes()) == record) { "Attempt state verification failed" }
        }
    }

    private fun saturatingIncrement(value: Int): Int = if (value == Int.MAX_VALUE) value else value + 1

    companion object {
        const val FILE_NAME = "attempts.state"
    }
}
