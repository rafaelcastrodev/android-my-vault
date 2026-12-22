package dev.myvault.feature.folders

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.PagingData
import androidx.paging.cachedIn
import dev.myvault.app.vaultContainer
import dev.myvault.data.media.MediaLibrary
import dev.myvault.domain.model.FolderSummary
import dev.myvault.domain.model.MediaScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * The Pastas tab (ADR 0017, D1/D2): the fixed "Sem pasta" entry with its
 * count, then the folders by name with their counts, paged by keyset and
 * refreshed by every change to `folders` or `media_items`.
 */
class FoldersViewModel(
    library: MediaLibrary,
    io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    val folders: Flow<PagingData<FolderSummary>> = folderPages(library).cachedIn(viewModelScope)

    /** Items without a folder; `null` until read and while locked. */
    val unfiledCount: StateFlow<Int?> =
        library
            .observe { it.media.count(MediaScope.Unfiled) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val editor = FolderEditor(library, viewModelScope, io)

    /** Row keys of the list (never the folder id). */
    val keys = OpaqueKeys()

    companion object {
        val Factory =
            viewModelFactory {
                initializer { FoldersViewModel(vaultContainer().mediaLibrary) }
            }
    }
}

/** "Mover para pasta" from the viewer or the player (ADR 0017, D4): one item at a time. */
class MoveToFolderViewModel(
    library: MediaLibrary,
    io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    val mover = FolderMover(library, viewModelScope, io)

    companion object {
        val Factory =
            viewModelFactory {
                initializer { MoveToFolderViewModel(vaultContainer().mediaLibrary) }
            }
    }
}
