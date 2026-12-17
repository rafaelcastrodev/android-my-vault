package dev.myvault.core.security

import android.content.ContentResolver
import android.os.SystemClock
import android.provider.Settings

/**
 * Monotonic time for the PIN attempt delay (ADR 0009, D4). Wall-clock time
 * can be changed by the user, so the delay is measured with
 * `elapsedRealtime`, which restarts at every boot; [bootCount] tells the
 * boots apart.
 */
interface BootClock {
    fun elapsedRealtimeMs(): Long

    /** `Settings.Global.BOOT_COUNT`, or `null` when the platform does not provide it. */
    fun bootCount(): Int?
}

class AndroidBootClock(
    private val contentResolver: ContentResolver,
) : BootClock {
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

    override fun bootCount(): Int? =
        try {
            Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT)
        } catch (_: Settings.SettingNotFoundException) {
            null
        }
}
