package dev.myvault.testing

import android.os.SystemClock
import dev.myvault.core.security.BootClock

/** Real clock plus an adjustable offset, for auto-lock deadlines in instrumented tests (ADR 0019, D1). */
class TestBootClock : BootClock {
    @Volatile
    var offsetMs: Long = 0

    @Volatile
    var boot: Int? = 1

    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime() + offsetMs

    override fun bootCount(): Int? = boot
}
