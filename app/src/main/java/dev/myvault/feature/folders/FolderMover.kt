package dev.myvault.feature.folders

import androidx.paging.PagingData
import androidx.paging.cachedIn
import dev.myvault.data.media.MediaLibrary
import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderSummary
import dev.myvault.domain.usecase.MoveMediaResult
import dev.myvault.domain.usecase.MoveMediaUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Result of a move, shown in a snackbar (ADR 0017, D3). */
sealed interface MoveMessage {
    /** [destination] null means "Sem pasta". */
    data class Moved(
        val itemCount: Int,
        val destination: FolderName?,
    ) : MoveMessage

    /** The chosen folder was deleted before the move. */
    data object FolderGone : MoveMessage

    data object Failed : MoveMessage
}

/**
 * The "Mover para pasta" sheet (ADR 0017, D3/D4): which items it moves, the
 * paged folders it offers and the result. The ids stay in memory only. A
 * move changes only `folderId`, in one transaction of chunks of 500 ids
 * (`MediaRepository.move`); no file is copied. "Nova pasta…" creates the
 * folder through [editor] and moves into it. Every lock closes the sheet and
 * drops the ids.
 *
 * @param onMoved called after a successful move (the gallery clears its selection).
 */
class FolderMover(
    private val library: MediaLibrary,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val onMoved: () -> Unit = {},
) {
    val editor = FolderEditor(library, scope, io)

    private val request = MutableStateFlow<Set<String>?>(null)

    /** The ids the open sheet moves; `null` when the sheet is closed. */
    val pending: StateFlow<Set<String>?> = request.asStateFlow()

    private val busyState = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = busyState.asStateFlow()

    private val messageState = MutableStateFlow<MoveMessage?>(null)
    val message: StateFlow<MoveMessage?> = messageState.asStateFlow()

    /** Destination folders; the pager starts when the sheet first collects it. */
    val folders: Flow<PagingData<FolderSummary>> = folderPages(library).cachedIn(scope)

    /** Row keys of the sheet (never the folder id). */
    val keys = OpaqueKeys()

    private var work: Job? = null

    init {
        scope.launch {
            library.sessionStates
                .distinctUntilChanged()
                .drop(1)
                .collect { reset() }
        }
    }

    fun open(ids: Set<String>) {
        if (ids.isEmpty() || busyState.value) return
        request.value = ids.toSet()
    }

    fun dismiss() {
        if (busyState.value) return
        request.value = null
        editor.dismissName()
    }

    fun moveToUnfiled() = move(null)

    fun moveTo(folder: Folder) = move(folder)

    fun startNewFolder() {
        if (request.value == null || busyState.value) return
        editor.startCreate { folder -> move(folder) }
    }

    private fun move(folder: Folder?) {
        val ids = request.value ?: return
        if (busyState.value) return
        val access = library.current()
        if (access == null) {
            reset()
            return
        }
        busyState.value = true
        work =
            scope.launch {
                val result =
                    try {
                        withContext(io) { MoveMediaUseCase(access.media)(ids, folder?.id) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                busyState.value = false
                if (!access.isOpen() || request.value !== ids) return@launch
                messageState.value =
                    when (result) {
                        is MoveMediaResult.Moved -> MoveMessage.Moved(result.count, folder?.name)
                        MoveMediaResult.FolderNotFound -> MoveMessage.FolderGone
                        null -> MoveMessage.Failed
                    }
                if (result is MoveMediaResult.Moved) {
                    request.value = null
                    onMoved()
                }
            }
    }

    fun consumeMessage() {
        messageState.value = null
    }

    /** Lock: closes the sheet, drops the ids, the name dialog and the message. */
    fun reset() {
        work?.cancel()
        work = null
        busyState.value = false
        request.value = null
        messageState.value = null
        editor.reset()
    }
}
