package dev.myvault.feature.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.InvalidatingPagingSourceFactory
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.TerminalSeparatorType
import androidx.paging.cachedIn
import androidx.paging.insertSeparators
import androidx.paging.map
import dev.myvault.app.vaultContainer
import dev.myvault.data.media.MediaDeleter
import dev.myvault.data.media.MediaExportGateway
import dev.myvault.data.media.MediaLibrary
import dev.myvault.data.media.MediaPagingSource
import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.GalleryMedia
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.SortOrder
import dev.myvault.feature.deletion.DeletionNotices
import dev.myvault.feature.deletion.MediaDeletion
import dev.myvault.feature.export.MediaExport
import dev.myvault.feature.folders.FolderEditor
import dev.myvault.feature.folders.FolderMover
import dev.myvault.feature.folders.observe
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.YearMonth
import java.time.ZoneId

/** One cell of the gallery grid. [key] is unique and stable within one order (Compose item key). */
sealed interface GalleryEntry {
    val key: String

    data class Media(
        val media: GalleryMedia,
        override val key: String,
    ) : GalleryEntry

    /** Full-width month header (D6). */
    data class MonthHeader(
        val month: YearMonth,
        override val key: String,
    ) : GalleryEntry
}

/**
 * Title of a folder grid (ADR 0017, D1): the folder (null for "Sem pasta")
 * and how many items it holds. [gone] means the folder no longer exists and
 * the route closes. [toString] leaves the name out.
 */
data class ScopeHeader(
    val folder: Folder? = null,
    val count: Int? = null,
    val gone: Boolean = false,
) {
    override fun toString(): String = "ScopeHeader(count=$count, gone=$gone)"
}

/**
 * "Todas as mídias" (ADR 0014) or, with another [scope], the content of one
 * folder or of "Sem pasta" (ADR 0017, D1) with the same grid, order and month
 * headers. A new [Pager] is built for every session state (each lock and
 * unlock) and every order change, so no pager outlives the session it read
 * from (D4). Its sources take the session's database when created and are
 * invalidated by every committed change to `media_items` (D1). Items become
 * [GalleryEntry.Media] with a month header wherever the month changes (D6).
 *
 * Selection (ADR 0017, D3): a set of ids in memory only, cleared by every lock
 * and after a move or a deletion; [mover] moves it and [deletion] deletes it
 * permanently (ADR 0018). [export] copies it to the device's gallery and
 * takes the exported items off it, so the ones that failed stay selected
 * (ADR 0021).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GalleryViewModel(
    private val library: MediaLibrary,
    private val orderStore: GalleryOrderStore,
    deleter: MediaDeleter,
    exporter: MediaExportGateway,
    val scope: MediaScope = MediaScope.All,
    /** Results left by a viewer or player that closed after deleting (ADR 0018, D5). */
    val notices: DeletionNotices = DeletionNotices(),
    io: CoroutineDispatcher = Dispatchers.IO,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : ViewModel() {
    val order: StateFlow<SortOrder> = orderStore.order

    val entries: Flow<PagingData<GalleryEntry>> =
        combine(library.sessionStates.distinctUntilChanged(), orderStore.order) { state, order -> state to order }
            .flatMapLatest { (_, order) -> pages(order) }
            .cachedIn(viewModelScope)

    private val selected = MutableStateFlow<Set<String>>(emptySet())

    /** Ids of the selected items; selection mode while not empty. */
    val selection: StateFlow<Set<String>> = selected.asStateFlow()

    val mover = FolderMover(library, viewModelScope, io, onMoved = ::clearSelection)

    /** Permanent deletion of the selection (ADR 0018, D3); clears the selection once done. */
    val deletion = MediaDeletion(library, deleter, viewModelScope, io, onDeleted = { clearSelection() })

    /** Export of the selection to the device's gallery (ADR 0021). */
    val export = MediaExport(library, exporter, viewModelScope, onExported = ::deselect)

    /** Rename and delete of the open folder (ADR 0017, D1). */
    val editor = FolderEditor(library, viewModelScope, io)

    /** Name and count of the open folder or of "Sem pasta"; empty for "Todas as mídias". */
    val header: StateFlow<ScopeHeader> =
        when (val current = scope) {
            MediaScope.All -> {
                MutableStateFlow(ScopeHeader())
            }

            else -> {
                library
                    .observe { access ->
                        val folder = (current as? MediaScope.InFolder)?.let { access.folders.get(it.folderId) }
                        if (current is MediaScope.InFolder && folder == null) {
                            ScopeHeader(gone = true)
                        } else {
                            ScopeHeader(folder, access.media.count(current))
                        }
                    }.map { it ?: ScopeHeader() }
                    .stateIn(viewModelScope, SharingStarted.Eagerly, ScopeHeader())
            }
        }

    init {
        viewModelScope.launch {
            library.sessionStates
                .distinctUntilChanged()
                .drop(1)
                .collect { clearSelection() }
        }
    }

    fun toggleOrder() = orderStore.toggle()

    /** Long press: enters selection mode with [id], or adds it when already selecting. */
    fun startSelection(id: String) {
        selected.value = selected.value + id
    }

    /** Tap while selecting. Deselecting the last item leaves selection mode. */
    fun toggle(id: String) {
        selected.value = selected.value.let { if (id in it) it - id else it + id }
    }

    fun clearSelection() {
        selected.value = emptySet()
    }

    private fun deselect(ids: Set<String>) {
        selected.value = selected.value - ids
    }

    fun moveSelection() = mover.open(selection.value)

    /** Opens the confirmation for the whole selection (ADR 0018, D2/D3). */
    fun deleteSelection() = deletion.request(selection.value)

    /** Opens the export confirmation for the whole selection (ADR 0021, E3). */
    fun exportSelection() = export.request(selection.value)

    private fun pages(order: SortOrder): Flow<PagingData<GalleryEntry>> {
        val sources = InvalidatingPagingSourceFactory { MediaPagingSource(library.current(), order, scope) }
        val pager = Pager(config = PAGING_CONFIG, pagingSourceFactory = sources)
        val zoneId = zone()
        return channelFlow {
            // Each repaired thumbnail, import, move or delete invalidates; no debounce (ADR 0014, risks).
            library.current()?.let { access -> launch { access.changes.collect { sources.invalidate() } } }
            pager.flow.map { it.toEntries(order, zoneId) }.collect { send(it) }
        }
    }

    companion object {
        /** D3: one page of 40 ahead of the viewport, at most 400 items held. */
        val PAGING_CONFIG =
            PagingConfig(
                pageSize = 40,
                prefetchDistance = 40,
                enablePlaceholders = false,
                initialLoadSize = 40,
                maxSize = 400,
            )

        val Factory =
            viewModelFactory {
                initializer {
                    val container = vaultContainer()
                    GalleryViewModel(
                        container.mediaLibrary,
                        container.galleryOrder,
                        container.mediaDeleter,
                        container.exporter,
                        notices = container.deletionNotices,
                    )
                }
            }

        /** A folder or "Sem pasta" (ADR 0017, D1): same grid and shared order, own scope. */
        fun factory(scope: MediaScope) =
            viewModelFactory {
                initializer {
                    val container = vaultContainer()
                    GalleryViewModel(
                        container.mediaLibrary,
                        container.galleryOrder,
                        container.mediaDeleter,
                        container.exporter,
                        scope,
                        container.deletionNotices,
                    )
                }
            }
    }
}

internal fun PagingData<GalleryMedia>.toEntries(
    order: SortOrder,
    zone: ZoneId,
): PagingData<GalleryEntry> {
    // The order is part of the key: after a toggle no key matches the old list, so the grid starts over.
    val prefix = order.name
    return map<GalleryMedia, GalleryEntry> { GalleryEntry.Media(it, "$prefix:${it.id}") }
        .insertSeparators(TerminalSeparatorType.SOURCE_COMPLETE) { before, after ->
            val next = (after as? GalleryEntry.Media)?.media ?: return@insertSeparators null
            val month = YearMonth.from(next.date.atZone(zone))
            val previous = (before as? GalleryEntry.Media)?.media?.let { YearMonth.from(it.date.atZone(zone)) }
            if (month == previous) null else GalleryEntry.MonthHeader(month, "$prefix:month:$month")
        }
}
