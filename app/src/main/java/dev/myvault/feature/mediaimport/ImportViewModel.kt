package dev.myvault.feature.mediaimport

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.myvault.app.vaultContainer
import dev.myvault.data.media.ImportPhase
import dev.myvault.data.media.ImportResult
import dev.myvault.data.media.ImportState
import dev.myvault.data.media.MediaImportGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Progress of the running import, for the progress dialog (spec 9.6). */
data class ImportProgressUi(
    val phase: ImportPhase,
    /** 0..1, or `null` when the total is unknown (indeterminate bar). */
    val fraction: Float?,
    val cancellable: Boolean,
)

data class ImportUiState(
    val progress: ImportProgressUi? = null,
    val result: ImportResult? = null,
    /** Decrypted thumbnail, in memory only (ADR 0011, D8). */
    val preview: ImageBitmap? = null,
) {
    val isRunning: Boolean get() = progress != null
}

/**
 * Screen side of the application-scoped importer (ADR 0011). It keeps no
 * import state of its own except the selection token captured when the
 * picker opens (D3) and the preview bitmap, so it can be disposed with the
 * navigation tree at every lock.
 */
class ImportViewModel(
    private val importer: MediaImportGateway,
    private val decode: (ByteArray) -> ImageBitmap? = ::decodePreview,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val preview = MutableStateFlow<ImageBitmap?>(null)
    private var selectionToken: Long? = null

    val uiState: StateFlow<ImportUiState> =
        combine(importer.state, preview) { state, bitmap ->
            when (state) {
                ImportState.Idle -> {
                    ImportUiState()
                }

                is ImportState.Running -> {
                    ImportUiState(progress = state.toUi())
                }

                is ImportState.Finished -> {
                    ImportUiState(result = state.result, preview = bitmap)
                }
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, ImportUiState())

    init {
        viewModelScope.launch {
            importer.state.collectLatest { state ->
                preview.value = null
                val name = (state as? ImportState.Finished)?.result?.thumbnailName() ?: return@collectLatest
                val bytes = importer.readThumbnail(name) ?: return@collectLatest
                try {
                    preview.value = withContext(decodeDispatcher) { decode(bytes) }
                } finally {
                    bytes.fill(0)
                }
            }
        }
    }

    /** The picker is about to open; `false` when locked (nothing to launch). */
    fun onPickRequested(): Boolean {
        if (uiState.value.isRunning) return false
        selectionToken = importer.selectionToken()
        return selectionToken != null
    }

    /** Picker result; `null` when the user closed it without choosing. */
    fun onPicked(uri: String?) {
        val token = selectionToken
        selectionToken = null
        if (uri == null || token == null) return
        // A selection from an earlier session is discarded by the importer (D3).
        importer.start(uri, token)
    }

    fun cancel() = importer.cancel()

    fun dismissResult() {
        preview.value = null
        importer.dismissResult()
    }

    companion object {
        val Factory =
            viewModelFactory {
                initializer { ImportViewModel(vaultContainer().importer) }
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
    return ImportProgressUi(phase, fraction, cancellable)
}

private fun ImportResult.thumbnailName(): String? =
    when (this) {
        is ImportResult.Imported -> thumbnailName
        is ImportResult.AlreadyInVault -> thumbnailName
        else -> null
    }

private fun decodePreview(bytes: ByteArray): ImageBitmap? =
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
