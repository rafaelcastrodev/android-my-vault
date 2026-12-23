package dev.myvault.core.session

import androidx.annotation.VisibleForTesting
import dev.myvault.core.security.UnlockedVaultKeys
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Application-scoped vault session (ADR 0009, D3): the only owner of the
 * unlocked keys and of the open database handle [H].
 *
 * Every [lock] increments the generation. An unlock captures the generation
 * before its slow work (PBKDF2, biometric prompt) and hands it to [open];
 * if a lock happened in between, the result is discarded: keys are wiped
 * and the database is closed, so an unlock that finishes after the app went
 * to the background never reopens the vault.
 *
 * @param openDatabase opens and validates the database (off the main thread).
 * @param closeScope where database handles are closed, off the main thread.
 */
class VaultSession<H : AutoCloseable>(
    private val openDatabase: suspend (UnlockedVaultKeys) -> H,
    private val closeScope: CoroutineScope,
    private val closeDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    enum class OpenResult { OPENED, SUPERSEDED }

    private class Open<H>(
        val keys: UnlockedVaultKeys,
        val handle: H,
    )

    private val guard = Any()
    private var generation = 0L
    private var current: Open<H>? = null
    private var pendingClose: Job? = null

    private val mutableUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = mutableUnlocked.asStateFlow()

    private val mutableGeneration = MutableStateFlow(0L)

    /** Incremented by every [lock]; observers reset sensitive UI state on each change. */
    val generations: StateFlow<Long> = mutableGeneration.asStateFlow()

    fun currentGeneration(): Long = synchronized(guard) { generation }

    /**
     * Opens the database with [keys] and installs both if no [lock] happened
     * since [expectedGeneration] was read. Takes ownership of [keys]: they are
     * closed on every path that does not install them.
     *
     * @throws Exception from [openDatabase]; [keys] are closed first.
     */
    suspend fun open(
        expectedGeneration: Long,
        keys: UnlockedVaultKeys,
    ): OpenResult {
        val closing =
            synchronized(guard) {
                if (generation != expectedGeneration) null else pendingClose ?: Job().apply { complete() }
            }
        if (closing == null) {
            keys.close()
            return OpenResult.SUPERSEDED
        }
        // A handle closed by an earlier lock must be released before the file is reopened.
        closing.join()
        val handle =
            try {
                openDatabase(keys)
            } catch (e: Throwable) {
                keys.close()
                throw e
            }
        val installed =
            synchronized(guard) {
                when {
                    generation != expectedGeneration -> {
                        false
                    }

                    current != null -> {
                        // Already unlocked by a concurrent path in the same generation.
                        false
                    }

                    else -> {
                        current = Open(keys, handle)
                        mutableUnlocked.value = true
                        true
                    }
                }
            }
        if (installed) return OpenResult.OPENED
        val alreadyOpen = synchronized(guard) { generation == expectedGeneration && current != null }
        keys.close()
        closeInBackground(handle)
        return if (alreadyOpen) OpenResult.OPENED else OpenResult.SUPERSEDED
    }

    /**
     * Locks now: invalidates in-flight unlocks, wipes the keys immediately
     * and closes the database off the calling thread (D2). Safe on the main
     * thread and when already locked.
     */
    fun lock() {
        val previous =
            synchronized(guard) {
                generation++
                mutableGeneration.value = generation
                mutableUnlocked.value = false
                current.also { current = null }
            }
        previous?.let {
            it.keys.close()
            closeInBackground(it.handle)
        }
    }

    /** Runs [block] with the unlocked keys, or returns `null` when locked. */
    fun <T> withKeys(block: (UnlockedVaultKeys) -> T): T? = synchronized(guard) { current?.keys?.let(block) }

    /**
     * Waits until every handle released by [lock] is closed. Instrumented
     * tests use it before a second session opens the same file in the same
     * process; [open] already waits for this session's own closes.
     */
    @VisibleForTesting
    suspend fun awaitPendingClose() {
        synchronized(guard) { pendingClose }?.join()
    }

    /** The open database handle, or `null` when locked. */
    fun databaseOrNull(): H? = synchronized(guard) { current?.handle }

    private fun closeInBackground(handle: H) {
        synchronized(guard) {
            val previous = pendingClose
            pendingClose =
                closeScope.launch(closeDispatcher) {
                    previous?.join()
                    try {
                        handle.close()
                    } catch (_: Exception) {
                        // A handle that failed to key may already be unusable; nothing to release.
                    }
                }
        }
    }
}
