package dev.myvault.data.settings

import dev.myvault.domain.model.AppPreferences
import dev.myvault.domain.model.AutoLockTimeout
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.repository.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** The auto-lock time as seen by the settings screen. */
interface AutoLockPreference {
    val autoLock: StateFlow<AutoLockTimeout>

    /** false when it could not be stored. */
    suspend fun setAutoLock(timeout: AutoLockTimeout): Boolean
}

/**
 * Preferences of the vault (ADR 0019, D2): read from `app_settings` at every
 * unlock, before the gate opens, and kept in memory for the life of the
 * process, so the auto-lock time is known synchronously in `onStop`.
 *
 * Changes update memory first and are then written through the repository of
 * the unlocked session ([repositoryOf] returns `null` when locked), in
 * [scope], so a write finishes even if the screen goes away. A failed load
 * keeps the values already in memory (the defaults at process start).
 *
 * @param onLoaded receives the values read at each unlock (the gallery order store).
 */
class VaultPreferences(
    private val repositoryOf: () -> SettingsRepository?,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onLoaded: (AppPreferences) -> Unit = {},
) : AutoLockPreference {
    private val mutableAutoLock = MutableStateFlow(AppPreferences.DEFAULT.autoLock)
    override val autoLock: StateFlow<AutoLockTimeout> = mutableAutoLock.asStateFlow()

    private val writes = Mutex()

    /** Reads the preferences of a session being opened. Never throws except on cancellation. */
    suspend fun load(repository: SettingsRepository) {
        val loaded =
            try {
                withContext(dispatcher) { repository.load() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return
            }
        mutableAutoLock.value = loaded.autoLock
        onLoaded(loaded)
    }

    /**
     * Applies [timeout] at once and stores it. Returns false when it could not
     * be stored (locked or database error); memory then goes back to the
     * previous value, unless another change happened meanwhile.
     */
    override suspend fun setAutoLock(timeout: AutoLockTimeout): Boolean {
        val previous = mutableAutoLock.value
        mutableAutoLock.value = timeout
        val stored = persist { it.setAutoLock(timeout) }
        if (!stored) mutableAutoLock.compareAndSet(timeout, previous)
        return stored
    }

    /** Stores the gallery order in the background; memory is owned by the gallery order store. */
    fun persistGalleryOrder(order: SortOrder) {
        scope.launch { persist { it.setGalleryOrder(order) } }
    }

    private suspend fun persist(write: suspend (SettingsRepository) -> Unit): Boolean =
        scope
            .async(dispatcher) {
                writes.withLock {
                    val repository = repositoryOf() ?: return@withLock false
                    try {
                        write(repository)
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                }
            }.await()
}
