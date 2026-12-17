package dev.myvault.feature.lock

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.Locale

/**
 * Remaining whole seconds (rounded up) of a PIN delay of [durationMs],
 * emitted on each second boundary and ending with 0.
 */
fun lockoutCountdown(durationMs: Long): Flow<Long> =
    flow {
        var remaining = durationMs
        while (remaining > 0) {
            emit((remaining + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND)
            val step = (remaining % MILLIS_PER_SECOND).takeIf { it != 0L } ?: MILLIS_PER_SECOND
            delay(step)
            remaining -= step
        }
        emit(0)
    }

/** `m:ss` for the delay message. */
fun formatLockout(seconds: Long): String = String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)

private const val MILLIS_PER_SECOND = 1_000L
