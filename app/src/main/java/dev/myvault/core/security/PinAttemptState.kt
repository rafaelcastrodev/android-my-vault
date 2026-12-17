package dev.myvault.core.security

import java.nio.ByteBuffer

/**
 * Persisted PIN attempt state (ADR 0009, D4).
 *
 * @property failures consecutive wrong PINs (an attempt in progress counts as one).
 * @property bootCount boot in which [lastFailureElapsedMs] was taken, or [NO_BOOT_COUNT].
 * @property lastFailureElapsedMs `elapsedRealtime` of the last counted failure.
 */
internal data class PinAttemptRecord(
    val failures: Int,
    val bootCount: Int,
    val lastFailureElapsedMs: Long,
) {
    companion object {
        const val NO_BOOT_COUNT = -1
        val EMPTY = PinAttemptRecord(failures = 0, bootCount = NO_BOOT_COUNT, lastFailureElapsedMs = 0)
    }
}

/**
 * `attempts.state`, version 1:
 * `"MVKA" | version (1) = 1 | failures (4, BE) | bootCount (4, BE) | lastFailureElapsedMs (8, BE)`.
 * Not secret and not authenticated: anyone able to write the app's private
 * files can reset it (spec 2.4: the delay does not stop offline or rooted
 * attacks).
 */
internal object PinAttemptFormat {
    const val VERSION = 1
    const val SIZE = 4 + 1 + 4 + 4 + 8
    private val MAGIC = byteArrayOf('M'.code.toByte(), 'V'.code.toByte(), 'K'.code.toByte(), 'A'.code.toByte())

    fun encode(record: PinAttemptRecord): ByteArray =
        ByteBuffer
            .allocate(SIZE)
            .put(MAGIC)
            .put(VERSION.toByte())
            .putInt(record.failures)
            .putInt(record.bootCount)
            .putLong(record.lastFailureElapsedMs)
            .array()

    /** `null` when [bytes] is not a valid version 1 record. */
    fun decode(bytes: ByteArray): PinAttemptRecord? {
        if (bytes.size != SIZE) return null
        for (index in MAGIC.indices) if (bytes[index] != MAGIC[index]) return null
        val buffer = ByteBuffer.wrap(bytes, MAGIC.size, SIZE - MAGIC.size)
        if (buffer.get().toInt() and 0xFF != VERSION) return null
        val failures = buffer.getInt()
        val bootCount = buffer.getInt()
        val lastFailure = buffer.getLong()
        if (failures < 0 || lastFailure < 0 || bootCount < PinAttemptRecord.NO_BOOT_COUNT) return null
        return PinAttemptRecord(failures, bootCount, lastFailure)
    }
}

/**
 * Delay policy (ADR 0003, ADR 0009 D4): four free errors, then
 * 30 s · 2^(n−5) after the n-th consecutive error, capped at one hour.
 * No automatic wipe.
 */
object PinAttemptPolicy {
    const val FREE_FAILURES = 4
    const val BASE_DELAY_MS = 30_000L
    const val MAX_DELAY_MS = 3_600_000L

    /** Delay imposed after [failures] consecutive errors. */
    fun delayAfterMs(failures: Int): Long {
        if (failures <= FREE_FAILURES) return 0
        val exponent = failures - FREE_FAILURES - 1
        // 30 s · 2^7 already exceeds the cap; avoids overflowing the shift.
        if (exponent >= MAX_EXPONENT) return MAX_DELAY_MS
        return minOf(BASE_DELAY_MS shl exponent, MAX_DELAY_MS)
    }

    private const val MAX_EXPONENT = 7
}
