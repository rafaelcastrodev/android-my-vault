package dev.myvault.feature.gallery

import dev.myvault.domain.model.SortOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Gallery order (ADR 0014, D5): application-scoped and in memory only, so it
 * survives locks and screen changes and is lost with the process. Newest
 * first by default; persisting it is M14.
 */
class GalleryOrderStore(
    initial: SortOrder = SortOrder.NEWEST_FIRST,
) {
    private val mutableOrder = MutableStateFlow(initial)
    val order: StateFlow<SortOrder> = mutableOrder.asStateFlow()

    fun toggle() {
        mutableOrder.update {
            when (it) {
                SortOrder.NEWEST_FIRST -> SortOrder.OLDEST_FIRST
                SortOrder.OLDEST_FIRST -> SortOrder.NEWEST_FIRST
            }
        }
    }
}
