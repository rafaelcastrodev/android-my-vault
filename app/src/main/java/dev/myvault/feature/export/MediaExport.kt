package dev.myvault.feature.export

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.myvault.app.vaultContainer
import dev.myvault.data.media.ExportState
import dev.myvault.data.media.MediaExportGateway
import dev.myvault.data.media.MediaLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What the open confirmation would export (ADR 0021, E3). [token] is the
 * session it belongs to. [toString] has only the count.
 */
data class ExportRequest(
    val ids: Set<String>,
    val token: Long,
    val removeAfter: Boolean = false,
) {
    override fun toString(): String = "ExportRequest(count=${ids.size}, removeAfter=$removeAfter)"
}

/**
 * The confirmation of an export, owned by a ViewModel like
 * [dev.myvault.feature.deletion.MediaDeletion]. [request] opens it with the
 * ids (memory only) and "Manter no Vault" chosen; [confirm] hands them to the
 * application-scoped [exporter], which owns progress and result
 * ([ExportStatusHost] shows them). Every lock drops the confirmation.
 *
 * @param onExported called with the ids that were published (the gallery takes them off its selection).
 */
class MediaExport(
    library: MediaLibrary,
    private val exporter: MediaExportGateway,
    scope: CoroutineScope,
    onExported: (Set<String>) -> Unit = {},
) {
    private val request = MutableStateFlow<ExportRequest?>(null)

    /** The open confirmation; `null` when it is closed. */
    val pending: StateFlow<ExportRequest?> = request.asStateFlow()

    init {
        scope.launch {
            library.sessionStates
                .distinctUntilChanged()
                .drop(1)
                .collect { dismiss() }
        }
        scope.launch {
            exporter.state.collect { state ->
                val exported = (state as? ExportState.Finished)?.report?.exportedIds.orEmpty()
                if (exported.isNotEmpty()) onExported(exported)
            }
        }
    }

    /** Opens the confirmation for [ids]; ignored while locked or while an export runs. */
    fun request(ids: Set<String>) {
        if (ids.isEmpty() || exporter.state.value is ExportState.Running) return
        val token = exporter.sessionToken() ?: return
        request.value = ExportRequest(ids.toSet(), token)
    }

    fun setRemoveAfter(removeAfter: Boolean) {
        request.value = request.value?.copy(removeAfter = removeAfter)
    }

    fun dismiss() {
        request.value = null
    }

    fun confirm() {
        val confirmed = request.value ?: return
        request.value = null
        // Refused by the exporter if the vault locked since the confirmation opened.
        exporter.start(confirmed.ids, confirmed.removeAfter, confirmed.token)
    }
}

/**
 * Export of the one item on screen in the viewer or the player (ADR 0021).
 * The routes watch [removedIds] (not every progress step): an item removed
 * from the vault gives way to the next photo, or closes the player.
 */
class ExportMediaViewModel(
    library: MediaLibrary,
    exporter: MediaExportGateway,
) : ViewModel() {
    val export = MediaExport(library, exporter, viewModelScope)
    val removedIds: StateFlow<Set<String>> =
        exporter.state
            .map { it.removedIds }
            .stateIn(viewModelScope, SharingStarted.Eagerly, exporter.state.value.removedIds)

    companion object {
        val Factory =
            viewModelFactory {
                initializer {
                    val container = vaultContainer()
                    ExportMediaViewModel(container.mediaLibrary, container.exporter)
                }
            }
    }
}

/** Ids the finished export removed from the vault; empty otherwise. */
val ExportState.removedIds: Set<String>
    get() = (this as? ExportState.Finished)?.report?.removedIds.orEmpty()
