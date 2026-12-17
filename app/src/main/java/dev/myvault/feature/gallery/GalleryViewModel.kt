package dev.myvault.feature.gallery

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface GalleryUiState {
    data object Loading : GalleryUiState

    data object Empty : GalleryUiState

    data object Error : GalleryUiState
}

/**
 * M1: there is no data layer yet (Room arrives in M2, paging in M9), so the library is always
 * empty. The state type already covers loading and error for the screens built on top of it.
 */
class GalleryViewModel : ViewModel() {
    private val mutableUiState = MutableStateFlow<GalleryUiState>(GalleryUiState.Empty)
    val uiState: StateFlow<GalleryUiState> = mutableUiState.asStateFlow()

    fun retry() {
        mutableUiState.value = GalleryUiState.Empty
    }
}
