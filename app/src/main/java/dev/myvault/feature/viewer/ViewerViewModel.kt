package dev.myvault.feature.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.myvault.data.viewer.PhotoNeighbors
import dev.myvault.data.viewer.PhotoRef
import dev.myvault.data.viewer.PhotoViewer
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.SortOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ViewerState<T : Any>(
    val ref: PhotoRef? = null,
    val request: Long = 0,
    val image: T? = null,
    val loading: Boolean = true,
    val failed: Boolean = false,
    val neighbors: PhotoNeighbors = PhotoNeighbors(null, null),
) {
    override fun toString(): String = "ViewerState(loading=$loading, failed=$failed)"
}

/**
 * Entry-owned memory only; waits for the UI to detach the previous image before loading.
 * Previous/next stay inside [scope], the listing the photo was opened from (ADR 0017, D4).
 */
class ViewerViewModel<T : Any>(
    private val viewer: PhotoViewer<T>,
    initial: PhotoRef,
    private val order: SortOrder,
    private val scope: MediaScope = MediaScope.All,
) : ViewModel() {
    private val generation = viewer.generation()
    private val mutableState = MutableStateFlow(ViewerState<T>(ref = initial))
    val state = mutableState.asStateFlow()
    private var work: Job? = null
    private var closed = false

    init {
        viewModelScope.launch {
            viewer.sessionStates.collect {
                if (!viewer.isOpen(generation)) close()
            }
        }
    }

    /** Called after a composition/frame with no previous bitmap. Also safe after rotation. */
    fun load(request: Long) {
        val current = state.value
        if (closed || current.request != request || !current.loading || work?.isActive == true) return
        work =
            viewModelScope.launch {
                val ref = current.ref ?: return@launch
                var neighborsFailed = false
                val neighbors =
                    try {
                        viewer.neighbors(ref, order, scope, generation)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        neighborsFailed = true
                        current.neighbors
                    }
                if (!valid(request)) return@launch
                mutableState.value = state.value.copy(neighbors = neighbors)
                try {
                    val image = viewer.load(ref, generation)
                    if (valid(request)) {
                        mutableState.value = state.value.copy(image = image, loading = false, failed = neighborsFailed)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    fail(request)
                } catch (_: OutOfMemoryError) {
                    fail(request)
                }
            }
    }

    private fun valid(request: Long): Boolean = !closed && state.value.request == request && viewer.isOpen(generation)

    private fun fail(request: Long) {
        if (valid(request)) mutableState.value = state.value.copy(loading = false, failed = true)
    }

    fun previous() =
        state.value.neighbors.previous
            ?.let(::select)

    fun next() =
        state.value.neighbors.next
            ?.let(::select)

    fun retry() = state.value.ref?.let(::select)

    /**
     * The photo on screen was deleted (ADR 0018, D3): shows the next photo of
     * the scope, else the previous one. The neighbours are read again from the
     * deleted photo's cursor, so they never include it. Returns `false` when
     * no photo is left (the route closes) or the viewer is closed.
     */
    suspend fun showAfterDeletion(): Boolean {
        val ref = state.value.ref ?: return false
        if (closed || !viewer.isOpen(generation)) return false
        work?.cancel()
        work = null
        val neighbors =
            try {
                viewer.neighbors(ref, order, scope, generation)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The neighbours read before the deletion are still those of the deleted photo.
                state.value.neighbors
            }
        if (closed || state.value.ref != ref) return false
        val target = neighbors.afterDeletion() ?: return false
        select(target)
        return true
    }

    private fun select(ref: PhotoRef) {
        if (closed || !viewer.isOpen(generation)) return
        work?.cancel()
        work = null
        mutableState.value = ViewerState(ref = ref, request = state.value.request + 1)
    }

    /** Explicit exit cancels before the navigation fade finishes. */
    fun close() {
        closed = true
        work?.cancel()
        work = null
        mutableState.value = ViewerState(loading = false)
    }

    override fun onCleared() = close()
}

/** Which photo replaces a deleted one (ADR 0018, D3): the next in the scope, else the previous. */
internal fun PhotoNeighbors.afterDeletion(): PhotoRef? = next ?: previous
