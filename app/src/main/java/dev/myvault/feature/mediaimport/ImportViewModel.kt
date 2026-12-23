package dev.myvault.feature.mediaimport

import android.content.IntentSender
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.myvault.app.vaultContainer
import dev.myvault.data.media.DeletionAnswer
import dev.myvault.data.media.ImportPhase
import dev.myvault.data.media.ImportResult
import dev.myvault.data.media.ImportState
import dev.myvault.data.media.MediaImportGateway
import dev.myvault.data.media.thumbnail
import dev.myvault.domain.model.ThumbnailRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Progress of the running import, per file and for the whole batch (spec 9.6; ADR 0020, D1). */
data class ImportProgressUi(
    val phase: ImportPhase,
    /** 0..1 for the current file, or `null` when its total is unknown (indeterminate bar). */
    val fraction: Float?,
    /** Whether "Cancelar" does something (the current item, or the items not started yet). */
    val cancellable: Boolean,
    val itemIndex: Int = 0,
    val itemCount: Int = 1,
    /** Cancel was pressed while the current item registers; the batch stops after it. */
    val stopRequested: Boolean = false,
) {
    val isBatch: Boolean get() = itemCount > 1

    /** 0..1 over the whole batch: finished items plus the known part of the current one. */
    val totalFraction: Float
        get() = ((itemIndex + (fraction ?: 0f)) / itemCount).coerceIn(0f, 1f)
}

data class ImportUiState(
    val progress: ImportProgressUi? = null,
    /** One result per selected item; empty while idle or running. */
    val results: List<ImportResult> = emptyList(),
) {
    /** The result of a single-item import, `null` for a batch (shown as a summary). */
    val result: ImportResult? get() = results.singleOrNull()

    val isBatchResult: Boolean get() = results.size > 1

    /** Preview of the vault copy, loaded by the app's image loader (ADR 0013, D8). */
    val thumbnail: ThumbnailRef? get() = result?.thumbnail

    val isRunning: Boolean get() = progress != null
}

/**
 * Screen side of the application-scoped importer (ADRs 0011 and 0012). It
 * keeps no import state of its own except the selection token captured when
 * the picker opens (D3) and the system delete request waiting to be
 * launched, so it can be disposed with the navigation tree at every lock.
 * The preview is a thumbnail reference; the image loader decrypts it.
 *
 * @param R the system delete request (`IntentSender` in the app).
 */
class ImportViewModel<R : Any>(
    private val importer: MediaImportGateway<R>,
) : ViewModel() {
    private var selectionToken: Long? = null
    private val mutableDeleteRequest = MutableStateFlow<R?>(null)

    /** System delete dialog to launch once; cleared by [onDeleteRequestLaunched]. */
    val deleteRequest: StateFlow<R?> = mutableDeleteRequest.asStateFlow()

    val uiState: StateFlow<ImportUiState> =
        importer.state
            .map { state ->
                when (state) {
                    ImportState.Idle -> ImportUiState()
                    is ImportState.Running -> ImportUiState(progress = state.toUi())
                    is ImportState.Finished -> ImportUiState(results = state.results)
                }
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ImportUiState())

    /** The picker is about to open; `false` when locked (nothing to launch). */
    fun onPickRequested(): Boolean {
        if (uiState.value.isRunning) return false
        selectionToken = importer.selectionToken()
        return selectionToken != null
    }

    /** Picker result, in selection order; empty when the user closed it without choosing. */
    fun onPicked(uris: List<String>) {
        val token = selectionToken
        selectionToken = null
        if (uris.isEmpty() || token == null) return
        // A selection from an earlier session is discarded by the importer (D3).
        importer.start(uris, token)
    }

    fun cancel() = importer.cancel()

    fun dismissResult() {
        importer.dismissResult()
    }

    /** "Excluir original" (ADR 0012, D2): asks the importer for the system request. */
    fun deleteOriginal() {
        viewModelScope.launch {
            importer.requestOriginalDeletion()?.let { mutableDeleteRequest.value = it }
        }
    }

    /** The request was handed to the activity; it is not launched again (rotation). */
    fun onDeleteRequestLaunched() {
        mutableDeleteRequest.value = null
    }

    /** Result of the system dialog; `null` when it could not be launched. */
    fun onDeleteAnswer(confirmed: Boolean?) {
        importer.onDeletionAnswer(
            when (confirmed) {
                true -> DeletionAnswer.CONFIRMED
                false -> DeletionAnswer.DECLINED
                null -> DeletionAnswer.NOT_SHOWN
            },
        )
    }

    /** "Manter original". */
    fun keepOriginal() = importer.keepOriginal()

    companion object {
        val Factory =
            viewModelFactory {
                initializer { ImportViewModel<IntentSender>(vaultContainer().importer) }
            }
    }
}

private fun ImportState.Running.toUi(): ImportProgressUi {
    val total = totalBytes
    val fraction =
        if (phase == ImportPhase.COPYING || total == null || total <= 0) {
            null
        } else {
            (processedBytes.toDouble() / total).toFloat().coerceIn(0f, 1f)
        }
    return ImportProgressUi(phase, fraction, canCancel, itemIndex, itemCount, stopRequested)
}
