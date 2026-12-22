package dev.myvault.feature.gallery

import dev.myvault.domain.model.SortOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet

/**
 * Gallery order (ADR 0014, D5): application-scoped, so it survives locks and
 * screen changes. Since M14 (ADR 0019, D2) it is restored from the encrypted
 * database at every unlock and each toggle is handed to [persist].
 */
class GalleryOrderStore(
    initial: SortOrder = SortOrder.NEWEST_FIRST,
    private val persist: (SortOrder) -> Unit = {},
) {
    private val mutableOrder = MutableStateFlow(initial)
    val order: StateFlow<SortOrder> = mutableOrder.asStateFlow()

    fun toggle() {
        val next =
            mutableOrder.updateAndGet {
                when (it) {
                    SortOrder.NEWEST_FIRST -> SortOrder.OLDEST_FIRST
                    SortOrder.OLDEST_FIRST -> SortOrder.NEWEST_FIRST
                }
            }
        persist(next)
    }

    /** The value read from the database at unlock; not written back. */
    fun restore(order: SortOrder) {
        mutableOrder.value = order
    }
}
