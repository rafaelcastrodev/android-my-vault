package dev.myvault.core.session

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs [task] once per process after an unlock (ADR 0010, D3), or after
 * every unlock when [everyUnlock] is set (import reconciliation, ADR 0011
 * D4), in the application scope and on [dispatcher].
 *
 * Every lock cancels a running pass; the next unlock starts it again until
 * one completes. A pass that fails, or returns `false` (nothing to work on,
 * e.g. locked in between), is retried at the next unlock. The generation
 * is observed together with the unlocked flag, so a lock and unlock that
 * StateFlow conflates into one value still restarts the pass.
 */
class UnlockMaintenance(
    private val isUnlocked: StateFlow<Boolean>,
    private val generations: StateFlow<Long>,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val everyUnlock: Boolean = false,
    private val task: suspend () -> Boolean,
) {
    /** A pass completed; with [everyUnlock] it stays `false` and [completedPasses] counts passes. */
    @Volatile
    var isDone: Boolean = false
        private set

    @Volatile
    var completedPasses: Int = 0
        private set

    fun start(): Job =
        scope.launch {
            combine(isUnlocked, generations) { unlocked, generation -> unlocked to generation }
                .collectLatest { (unlocked, _) ->
                    if (!unlocked || isDone) return@collectLatest
                    val completed =
                        try {
                            withContext(dispatcher) { task() }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Database or file-system error; the pass is retried at the next unlock.
                            false
                        }
                    if (completed) {
                        completedPasses++
                        if (!everyUnlock) isDone = true
                    }
                }
        }
}
