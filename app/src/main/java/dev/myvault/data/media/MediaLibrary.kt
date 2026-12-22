package dev.myvault.data.media

import androidx.room3.InvalidationTracker
import dev.myvault.core.database.VaultDatabaseHandle
import dev.myvault.core.session.VaultSession
import dev.myvault.data.folder.RoomFolderRepository
import dev.myvault.domain.repository.FolderRepository
import dev.myvault.domain.repository.MediaRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/**
 * The media table of one unlocked session (ADR 0014, D1/D4). Taken by a
 * paging source when it is created; it never opens anything.
 *
 * @param isOpen false once the session that handed it out was locked.
 * @param changes one emission per committed change to `media_items`.
 * @param folders the folders of the same session (ADR 0017).
 * @param folderChanges one emission per committed change to `folders` or
 *   `media_items`: names and counts of the folder list (ADR 0017, D2).
 */
class LibraryAccess(
    val media: MediaRepository,
    val isOpen: () -> Boolean,
    val changes: Flow<Unit>,
    val folders: FolderRepository,
    val folderChanges: Flow<Unit>,
)

/** Identifies a session state: a new value at every lock and every unlock. */
data class SessionState(
    val generation: Long,
    val unlocked: Boolean,
)

interface MediaLibrary {
    val sessionStates: Flow<SessionState>

    /** The library of the unlocked session, or `null` when locked. */
    fun current(): LibraryAccess?
}

/** [MediaLibrary] over the app's [VaultSession] and its SQLCipher database. */
class SessionMediaLibrary(
    private val session: VaultSession<VaultDatabaseHandle>,
) : MediaLibrary {
    override val sessionStates: Flow<SessionState> =
        combine(session.generations, session.isUnlocked) { generation, unlocked -> SessionState(generation, unlocked) }

    override fun current(): LibraryAccess? {
        val generation = session.currentGeneration()
        val database = session.databaseOrNull()?.database ?: return null
        // A lock between the two reads would hand out a closed database.
        if (session.currentGeneration() != generation) return null
        val tracker: InvalidationTracker = database.invalidationTracker
        return LibraryAccess(
            media = RoomMediaRepository(database),
            isOpen = { session.currentGeneration() == generation && session.isUnlocked.value },
            changes = tracker.createFlow(MEDIA_TABLE, emitInitialState = false).map { },
            folders = RoomFolderRepository(database),
            folderChanges = tracker.createFlow(FOLDER_TABLE, MEDIA_TABLE, emitInitialState = false).map { },
        )
    }

    private companion object {
        const val MEDIA_TABLE = "media_items"
        const val FOLDER_TABLE = "folders"
    }
}
