package dev.myvault.feature.folders

import androidx.paging.InvalidatingPagingSourceFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import dev.myvault.data.folder.FolderPagingSource
import dev.myvault.data.media.LibraryAccess
import dev.myvault.data.media.MediaLibrary
import dev.myvault.domain.model.FolderSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/** Same window as the gallery (ADR 0014, D3): pages of 40, at most 400 folders held. */
val FOLDER_PAGING_CONFIG =
    PagingConfig(
        pageSize = 40,
        prefetchDistance = 40,
        enablePlaceholders = false,
        initialLoadSize = 40,
        maxSize = 400,
    )

/**
 * Folders with counts, paged by name (ADR 0017, D2): a new pager for every
 * session state, whose sources are invalidated by every committed change to
 * `folders` or `media_items` of that session.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun folderPages(library: MediaLibrary): Flow<PagingData<FolderSummary>> =
    library.sessionStates.distinctUntilChanged().flatMapLatest {
        val sources = InvalidatingPagingSourceFactory { FolderPagingSource(library.current()) }
        val pager = Pager(config = FOLDER_PAGING_CONFIG, pagingSourceFactory = sources)
        channelFlow {
            library.current()?.let { access -> launch { access.folderChanges.collect { sources.invalidate() } } }
            pager.flow.collect { send(it) }
        }
    }

/**
 * [read] on the session's library now and after every change to `folders` or
 * `media_items`; `null` while locked. A failed read emits `null` as well.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T : Any> MediaLibrary.observe(read: suspend (LibraryAccess) -> T?): Flow<T?> =
    sessionStates.distinctUntilChanged().flatMapLatest {
        val access = current() ?: return@flatMapLatest flowOf(null)
        access.folderChanges
            .onStart { emit(Unit) }
            .mapLatest {
                try {
                    if (access.isOpen()) read(access) else null
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
    }

/**
 * Lazy-list keys without private data (ADR 0017). Compose's lazy layouts keep
 * the key of an item with saved state in the activity's saved state, so a
 * folder id must not be the key: each id gets a number, in memory, for the
 * life of the holder.
 */
class OpaqueKeys {
    private val keys = HashMap<String, Long>()
    private var next = 0L

    @Synchronized
    fun of(id: String): Long = keys.getOrPut(id) { next++ }
}
