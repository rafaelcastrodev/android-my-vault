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
import dev.myvault.data.media.MediaLibrary
import dev.myvault.data.media.MediaPagingSource
import dev.myvault.domain.model.GalleryMedia
import dev.myvault.domain.model.SortOrder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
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
 * "Todas as mídias" (ADR 0014). A new [Pager] is built for every session
 * state (each lock and unlock) and every order change, so no pager outlives
 * the session it read from (D4). Its sources take the session's database
 * when created and are invalidated by every committed change to
 * `media_items` (D1). Items become [GalleryEntry.Media] with a month header
 * wherever the month changes (D6).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GalleryViewModel(
    private val library: MediaLibrary,
    private val orderStore: GalleryOrderStore,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : ViewModel() {
    val order: StateFlow<SortOrder> = orderStore.order

    val entries: Flow<PagingData<GalleryEntry>> =
        combine(library.sessionStates.distinctUntilChanged(), orderStore.order) { state, order -> state to order }
            .flatMapLatest { (_, order) -> pages(order) }
            .cachedIn(viewModelScope)

    fun toggleOrder() = orderStore.toggle()

    private fun pages(order: SortOrder): Flow<PagingData<GalleryEntry>> {
        val sources = InvalidatingPagingSourceFactory { MediaPagingSource(library.current(), order) }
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
                    GalleryViewModel(container.mediaLibrary, container.galleryOrder)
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
