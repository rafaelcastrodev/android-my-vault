package dev.myvault.data.media

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * A [MediaLibrary] over in-memory repositories. Writes through the
 * repositories emit on [changes] and [folderChanges], like Room's
 * invalidation tracker; [lock] and [unlock] move the session state.
 */
class FakeMediaLibrary : MediaLibrary {
    val states = MutableStateFlow(SessionState(generation = 0, unlocked = true))
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    val folderChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 64)
    var accesses = 0

    var repository: InMemoryMediaRepository = InMemoryMediaRepository()
        set(value) {
            field = value
            folders = InMemoryFolderRepository(value)
            wire()
        }

    var folders: InMemoryFolderRepository = InMemoryFolderRepository(repository)
        private set

    init {
        wire()
    }

    private fun wire() {
        val emit = {
            changes.tryEmit(Unit)
            folderChanges.tryEmit(Unit)
            Unit
        }
        repository.onWrite = emit
        folders.onWrite = emit
        val current = folders
        repository.folderExists = current::exists
    }

    override val sessionStates = states

    override fun current(): LibraryAccess? {
        val state = states.value
        if (!state.unlocked) return null
        accesses++
        return LibraryAccess(
            media = repository,
            isOpen = { states.value == state },
            changes = changes,
            folders = folders,
            folderChanges = folderChanges,
        )
    }

    fun lock() {
        states.value = SessionState(states.value.generation + 1, unlocked = false)
    }

    fun unlock() {
        states.value = states.value.copy(unlocked = true)
    }
}
