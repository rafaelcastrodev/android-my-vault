package dev.myvault.feature.folders

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.myvault.data.media.LibraryAccess
import dev.myvault.data.media.MediaLibrary
import dev.myvault.domain.model.Folder
import dev.myvault.domain.model.FolderName
import dev.myvault.domain.model.FolderNameError
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.usecase.CreateFolderUseCase
import dev.myvault.domain.usecase.FolderResult
import dev.myvault.domain.usecase.RenameFolderUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why the folder-name dialog refused a name; every message is generic. */
enum class FolderNameProblem { EMPTY, TOO_LONG, DUPLICATE, NOT_FOUND, FAILED }

/**
 * The folder-name dialog (ADR 0017, D5). The typed text is snapshot state held
 * by the ViewModel that owns the editor: it never enters `rememberSaveable`,
 * a `Bundle` or `SavedStateHandle`, and it is dropped with the dialog.
 */
@Stable
class FolderNameDialogState internal constructor(
    val renaming: Boolean,
    initialText: String,
) {
    var text: String by mutableStateOf(initialText)
        internal set
    var problem: FolderNameProblem? by mutableStateOf(null)
        internal set
    var busy: Boolean by mutableStateOf(false)
        internal set

    override fun toString(): String = "FolderNameDialogState(renaming=$renaming, busy=$busy)"
}

/** Confirmation of a folder deletion, with the number of items that become unfiled (ADR 0017). */
class FolderDeleteRequest internal constructor(
    val folderId: String,
    val name: FolderName,
    val itemCount: Int,
) {
    override fun toString(): String = "FolderDeleteRequest(count=$itemCount)"
}

/** Outcome shown in a snackbar. No folder name, path or detail reaches logs. */
sealed interface FolderMessage {
    data class Deleted(
        val itemCount: Int,
    ) : FolderMessage

    data object Failed : FolderMessage
}

/**
 * Create, rename and delete folders (RF-05, ADR 0017) for the ViewModel that
 * owns it, in its [scope]. Each operation takes the library of the unlocked
 * session when it starts and drops its result if that session was locked
 * meanwhile. Every lock discards the dialogs and the pending confirmation.
 */
class FolderEditor(
    private val library: MediaLibrary,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private sealed interface NameTarget {
        class Create(
            val onCreated: (suspend (Folder) -> Unit)?,
        ) : NameTarget

        class Rename(
            val folderId: String,
        ) : NameTarget
    }

    private val nameDialogState = MutableStateFlow<FolderNameDialogState?>(null)
    val nameDialog: StateFlow<FolderNameDialogState?> = nameDialogState.asStateFlow()

    private val deleteState = MutableStateFlow<FolderDeleteRequest?>(null)
    val deleteRequest: StateFlow<FolderDeleteRequest?> = deleteState.asStateFlow()

    private val messageState = MutableStateFlow<FolderMessage?>(null)
    val message: StateFlow<FolderMessage?> = messageState.asStateFlow()

    private var target: NameTarget? = null
    private var work: Job? = null

    init {
        scope.launch {
            library.sessionStates
                .distinctUntilChanged()
                .drop(1)
                .collect { reset() }
        }
    }

    /** Opens the empty name dialog; [onCreated] runs after the folder exists (create and move, D3). */
    fun startCreate(onCreated: (suspend (Folder) -> Unit)? = null) {
        if (work?.isActive == true) return
        target = NameTarget.Create(onCreated)
        nameDialogState.value = FolderNameDialogState(renaming = false, initialText = "")
    }

    fun startRename(folder: Folder) {
        if (work?.isActive == true) return
        target = NameTarget.Rename(folder.id)
        nameDialogState.value = FolderNameDialogState(renaming = true, initialText = folder.name.value)
    }

    fun onNameChange(text: String) {
        val dialog = nameDialogState.value ?: return
        if (dialog.busy) return
        dialog.text = text
        dialog.problem = null
    }

    fun confirmName() {
        val dialog = nameDialogState.value ?: return
        val current = target ?: return
        if (dialog.busy) return
        val access = library.current()
        if (access == null) {
            reset()
            return
        }
        dialog.busy = true
        val text = dialog.text
        work =
            scope.launch {
                val result =
                    try {
                        withContext(io) {
                            when (current) {
                                is NameTarget.Create -> CreateFolderUseCase(access.folders)(text)
                                is NameTarget.Rename -> RenameFolderUseCase(access.folders)(current.folderId, text)
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                if (!access.isOpen() || nameDialogState.value !== dialog) return@launch
                when (result) {
                    is FolderResult.Success -> {
                        nameDialogState.value = null
                        target = null
                        (current as? NameTarget.Create)?.onCreated?.invoke(result.folder)
                    }

                    is FolderResult.InvalidName -> {
                        dialog.fail(
                            when (result.error) {
                                FolderNameError.EMPTY -> FolderNameProblem.EMPTY
                                FolderNameError.TOO_LONG -> FolderNameProblem.TOO_LONG
                            },
                        )
                    }

                    FolderResult.DuplicateName -> {
                        dialog.fail(FolderNameProblem.DUPLICATE)
                    }

                    FolderResult.NotFound -> {
                        dialog.fail(FolderNameProblem.NOT_FOUND)
                    }

                    null -> {
                        dialog.fail(FolderNameProblem.FAILED)
                    }
                }
            }
    }

    private fun FolderNameDialogState.fail(reason: FolderNameProblem) {
        problem = reason
        busy = false
    }

    fun dismissName() {
        if (nameDialogState.value?.busy == true) return
        nameDialogState.value = null
        target = null
    }

    /** Reads the folder and its current count, then asks for confirmation. */
    fun requestDelete(folderId: String) {
        if (work?.isActive == true) return
        val access = library.current() ?: return
        work =
            scope.launch {
                val request =
                    try {
                        withContext(io) { readDeleteRequest(access, folderId) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                if (!access.isOpen()) return@launch
                if (request == null) {
                    messageState.value = FolderMessage.Failed
                } else {
                    deleteState.value = request
                }
            }
    }

    private suspend fun readDeleteRequest(
        access: LibraryAccess,
        folderId: String,
    ): FolderDeleteRequest? {
        val folder = access.folders.get(folderId) ?: return null
        return FolderDeleteRequest(folder.id, folder.name, access.media.count(MediaScope.InFolder(folder.id)))
    }

    /** Unfiles the items and deletes the folder in one transaction (ADR 0017). */
    fun confirmDelete() {
        val request = deleteState.value ?: return
        if (work?.isActive == true) return
        val access = library.current()
        if (access == null) {
            reset()
            return
        }
        work =
            scope.launch {
                val deleted =
                    try {
                        withContext(io) { access.folders.delete(request.folderId) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                if (!access.isOpen()) return@launch
                deleteState.value = null
                messageState.value = if (deleted) FolderMessage.Deleted(request.itemCount) else FolderMessage.Failed
            }
    }

    fun dismissDelete() {
        deleteState.value = null
    }

    fun consumeMessage() {
        messageState.value = null
    }

    /** Lock: drops dialogs, confirmation, message and any running work. */
    fun reset() {
        work?.cancel()
        work = null
        target = null
        nameDialogState.value = null
        deleteState.value = null
        messageState.value = null
    }
}
