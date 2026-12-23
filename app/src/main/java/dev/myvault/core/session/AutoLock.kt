package dev.myvault.core.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import dev.myvault.core.security.BootClock
import dev.myvault.domain.model.AutoLockTimeout
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Pure decisions of the auto-lock (ADR 0019, D1). Times are `elapsedRealtime`. */
object AutoLockPolicy {
    /** The vault stays open in the background until [lockAtMs] of boot [bootCount]. */
    data class Deadline(
        val stoppedAtMs: Long,
        val lockAtMs: Long,
        val bootCount: Int?,
    )

    sealed interface OnStop {
        data object LockNow : OnStop

        data class Wait(
            val deadline: Deadline,
        ) : OnStop
    }

    /** "Imediatamente", or a screen already off when the activity stops, lock at once. */
    fun onStop(
        timeout: AutoLockTimeout,
        interactive: Boolean,
        nowMs: Long,
        bootCount: Int?,
    ): OnStop =
        if (timeout == AutoLockTimeout.IMMEDIATE || !interactive) {
            OnStop.LockNow
        } else {
            OnStop.Wait(Deadline(nowMs, nowMs + timeout.delayMs, bootCount))
        }

    /** Locks on return when the deadline passed, the boot changed or the clock went backwards. */
    fun expired(
        deadline: Deadline,
        nowMs: Long,
        bootCount: Int?,
    ): Boolean = bootCount != deadline.bootCount || nowMs < deadline.stoppedAtMs || nowMs >= deadline.lockAtMs
}

/** Delivers "screen off" from a grace period until the next lock or stop (ADR 0019, D1). */
interface ScreenOffSignal {
    val registered: Boolean

    fun register(onScreenOff: () -> Unit)

    fun unregister()
}

/** Context-registered `ACTION_SCREEN_OFF` receiver (a protected broadcast: only the system sends it). */
class AndroidScreenOffSignal(
    context: Context,
) : ScreenOffSignal {
    private val appContext = context.applicationContext
    private val guard = Any()
    private var receiver: BroadcastReceiver? = null

    override val registered: Boolean get() = synchronized(guard) { receiver != null }

    override fun register(onScreenOff: () -> Unit) {
        synchronized(guard) {
            if (receiver != null) return
            val created =
                object : BroadcastReceiver() {
                    override fun onReceive(
                        context: Context,
                        intent: Intent,
                    ) {
                        if (intent.action == Intent.ACTION_SCREEN_OFF) onScreenOff()
                    }
                }
            // ContextCompat: the exported flag exists since API 33 (ADR 0023).
            ContextCompat.registerReceiver(
                appContext,
                created,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiver = created
        }
    }

    override fun unregister() {
        synchronized(guard) {
            receiver?.let(appContext::unregisterReceiver)
            receiver = null
        }
    }
}

/**
 * Auto-lock with a grace period in the background (ADR 0019, D1).
 *
 * - [onStop] (activity stopped, not a configuration change): locks at once
 *   for "Imediatamente", when the screen is already off, or when the vault
 *   is not open; otherwise records a deadline in memory.
 * - [onStart]: before the first frame, locks if the deadline passed, the
 *   boot count changed or `elapsedRealtime` went backwards. This check is
 *   the guarantee; the process may be frozen in the background.
 * - While a deadline is pending, a screen-off broadcast locks, and a timer in
 *   [scope] locks when the time runs out; both are best effort (a frozen
 *   process receives neither until it runs again).
 * - Android 14+ queues context-registered broadcasts for a cached (frozen)
 *   app and delivers them when it runs again, possibly after [onStart]. So
 *   the screen-off receiver stays registered after a return within the grace
 *   period, and a screen-off delivered then still locks; it is dropped at the
 *   next stop that locks, at the screen-off itself or when the timer fires.
 *
 * The deadline lives only in memory: process death always restarts locked.
 */
class AutoLock(
    private val clock: BootClock,
    private val timeout: () -> AutoLockTimeout,
    private val isUnlocked: () -> Boolean,
    private val lock: () -> Unit,
    private val screenOff: ScreenOffSignal,
    private val scope: CoroutineScope,
    private val timerDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val guard = Any()
    private var deadline: AutoLockPolicy.Deadline? = null
    private var timer: Job? = null

    /** The pending deadline, for tests and diagnostics. */
    val pendingDeadline: AutoLockPolicy.Deadline? get() = synchronized(guard) { deadline }

    fun onStop(interactive: Boolean) {
        if (!isUnlocked()) {
            disarm()
            screenOff.unregister()
            lock()
            return
        }
        when (
            val decision =
                AutoLockPolicy.onStop(timeout(), interactive, clock.elapsedRealtimeMs(), clock.bootCount())
        ) {
            AutoLockPolicy.OnStop.LockNow -> {
                disarm()
                screenOff.unregister()
                lock()
            }

            is AutoLockPolicy.OnStop.Wait -> {
                arm(decision.deadline)
            }
        }
    }

    fun onStart() {
        val pending = disarm() ?: return
        if (AutoLockPolicy.expired(pending, clock.elapsedRealtimeMs(), clock.bootCount())) {
            screenOff.unregister()
            lock()
        }
        // Otherwise the receiver stays: a screen-off queued while the process was frozen may
        // only be delivered now, and the screen did turn off during the grace period.
    }

    /**
     * Screen turned off during the grace period, or a screen-off queued while the process was
     * frozen arrived after the return. The screen off always locks an open vault (D1).
     */
    fun onScreenOff() {
        disarm()
        screenOff.unregister()
        if (isUnlocked()) lock()
    }

    /** Whether the screen-off receiver is registered, for tests and diagnostics. */
    val listeningForScreenOff: Boolean get() = screenOff.registered

    private fun arm(next: AutoLockPolicy.Deadline) {
        synchronized(guard) {
            timer?.cancel()
            deadline = next
            timer =
                scope.launch(timerDispatcher) {
                    delay(next.lockAtMs - next.stoppedAtMs)
                    expire(next)
                }
        }
        screenOff.register(::onScreenOff)
    }

    private fun expire(expected: AutoLockPolicy.Deadline) {
        val fire =
            synchronized(guard) {
                if (deadline !== expected) return
                deadline = null
                timer = null
                true
            }
        if (fire) {
            screenOff.unregister()
            lock()
        }
    }

    private fun disarm(): AutoLockPolicy.Deadline? {
        val previous =
            synchronized(guard) {
                val current = deadline
                deadline = null
                timer?.cancel()
                timer = null
                current
            }
        return previous
    }
}
