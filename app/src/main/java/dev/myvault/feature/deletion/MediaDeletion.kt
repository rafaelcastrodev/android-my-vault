package dev.myvault.feature.deletion

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.myvault.app.vaultContainer
import dev.myvault.data.media.MediaDeleter
import dev.myvault.data.media.MediaDeletionResult
import dev.myvault.data.media.MediaLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Result of a deletion, shown in a snackbar (ADR 0018, D5). No id or name. */
sealed interface DeleteMessage {
    /** "N mídias excluídas"; with [filesPending], "…; alguns arquivos serão removidos depois". */
    data class Deleted(
        val count: Int,
        val filesPending: Boolean,
    ) : DeleteMessage

    /** Refused because an import is running or its result is open (D4). */
    data object ImportBusy : DeleteMessage

    /** "Não foi possível excluir": the transaction failed and nothing changed. */
    data object Failed : DeleteMessage
}

/**
 * A finished deletion: the ids it was asked for and its message. [toString]
 * leaves the ids out.
 */
data class DeletionOutcome(
    val ids: Set<String>,
    val message: DeleteMessage,
) {
    val deleted: Boolean get() = message is DeleteMessage.Deleted

    override fun toString(): String = "DeletionOutcome(count=${ids.size}, message=$message)"
}

/**
 * The confirmation and the run of a permanent deletion (ADR 0018, D2–D5),
 * owned by a ViewModel like the M12 move ([dev.myvault.feature.folders.FolderMover]).
 * [request] opens the confirmation with the ids (memory only); [confirm]
 * closes it and deletes all of them through [deleter] in one transaction,
 * on [io], in the ViewModel's [scope]. Every lock drops the confirmation and
 * the outcome; a deletion already past its start still unlinks the files of
 * the rows it committed ([MediaDeleter]).
 *
 * @param onDeleted called after a successful deletion (the gallery clears its selection).
 */
class MediaDeletion(
    private val library: MediaLibrary,
    private val deleter: MediaDeleter,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val onDeleted: (Set<String>) -> Unit = {},
) {
    private val request = MutableStateFlow<Set<String>?>(null)

    /** Ids the open confirmation would delete; `null` when it is closed. */
    val pending: StateFlow<Set<String>?> = request.asStateFlow()

    private val busyState = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = busyState.asStateFlow()

    private val outcomeState = MutableStateFlow<DeletionOutcome?>(null)

    /** The last finished deletion, until [consumeOutcome]. */
    val outcome: StateFlow<DeletionOutcome?> = outcomeState.asStateFlow()

    private var work: Job? = null

    init {
        scope.launch {
            library.sessionStates
                .distinctUntilChanged()
                .drop(1)
                .collect { reset() }
        }
    }

    /** Opens the confirmation for [ids]; ignored while a deletion runs. */
    fun request(ids: Set<String>) {
        if (ids.isEmpty() || busyState.value) return
        request.value = ids.toSet()
    }

    fun dismiss() {
        request.value = null
    }

    fun confirm() {
        val ids = request.value ?: return
        if (busyState.value) return
        request.value = null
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
                        withContext(io) { deleter.delete(access.media, ids) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        MediaDeletionResult.Failed
                    }
                busyState.value = false
                // A result that arrives after a lock is dropped; the grid of the next session is fresh.
                if (!access.isOpen()) return@launch
                val message =
                    when (result) {
                        is MediaDeletionResult.Deleted -> DeleteMessage.Deleted(result.count, result.filesPending)
                        MediaDeletionResult.ImportBusy -> DeleteMessage.ImportBusy
                        MediaDeletionResult.Failed -> DeleteMessage.Failed
                    }
                outcomeState.value = DeletionOutcome(ids, message)
                if (result is MediaDeletionResult.Deleted) onDeleted(ids)
            }
    }

    fun consumeOutcome() {
        outcomeState.value = null
    }

    /** Lock: closes the confirmation and drops the outcome. */
    fun reset() {
        work?.cancel()
        work = null
        busyState.value = false
        request.value = null
        outcomeState.value = null
    }
}

/**
 * Deletion messages that must outlive the route that produced them (ADR 0018,
 * D3/D5): the player always closes after deleting, the viewer when no photo is
 * left. The grid underneath shows them. Application-scoped; cleared at every
 * lock.
 */
class DeletionNotices {
    private val state = MutableStateFlow<DeleteMessage?>(null)
    val message: StateFlow<DeleteMessage?> = state.asStateFlow()

    fun post(message: DeleteMessage) {
        state.value = message
    }

    fun consume() {
        state.value = null
    }
}

/**
 * Deletion of the one item on screen in the viewer or the player (ADR 0018,
 * D3). The route reacts to [MediaDeletion.outcome]: the viewer moves to the
 * next photo, the player closes; a route that closes hands the message to
 * [notices].
 */
class DeleteMediaViewModel(
    library: MediaLibrary,
    deleter: MediaDeleter,
    val notices: DeletionNotices,
    io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    val deletion = MediaDeletion(library, deleter, viewModelScope, io)

    companion object {
        val Factory =
            viewModelFactory {
                initializer {
                    val container = vaultContainer()
                    DeleteMediaViewModel(container.mediaLibrary, container.mediaDeleter, container.deletionNotices)
                }
            }
    }
}
