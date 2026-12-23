package dev.myvault.data.media

import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.crypto.VaultObjectFormat
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.ObjectReservation
import dev.myvault.core.storage.StorageException
import dev.myvault.core.storage.StoredObject
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.core.storage.WritePhase
import dev.myvault.core.storage.WriteProgress
import dev.myvault.data.thumbnail.ThumbnailLoader
import dev.myvault.domain.model.ImportErrorCode
import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.ThumbnailRef
import dev.myvault.domain.repository.ImportOperationRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/** Step shown by the import UI (spec 9.6). */
enum class ImportPhase { COPYING, ENCRYPTING, VERIFYING }

/** Why an import failed; the original is untouched in every case. */
enum class ImportFailure(
    val code: ImportErrorCode,
) {
    SOURCE_UNREADABLE(ImportErrorCodes.SOURCE_UNREADABLE),
    UNSUPPORTED_TYPE(ImportErrorCodes.UNSUPPORTED_TYPE),
    STORAGE_FULL(ImportErrorCodes.STORAGE_FULL),
    VALIDATION_FAILED(ImportErrorCodes.VALIDATION_FAILED),
    STORAGE_ERROR(ImportErrorCodes.STORAGE_ERROR),
    INTERNAL_ERROR(ImportErrorCodes.INTERNAL_ERROR),
}

/** How the deletion of the original ended, or why it was not offered (ADR 0012). */
enum class OriginalOutcome(
    /** Persisted with the terminal status; `null` when there is none. */
    val code: ImportErrorCode?,
) {
    /** The source reported `FileNotFoundException` after the request (`COMPLETED`). */
    DELETED(null),

    /** "Manter original". */
    KEPT(ImportErrorCodes.ORIGINAL_KEPT),

    /** Declined in the system dialog; the source still opens. */
    DECLINED(ImportErrorCodes.DELETE_DECLINED),

    /** Confirmed, or the dialog could not be shown, and the source still opens. */
    FAILED(ImportErrorCodes.DELETE_FAILED),

    /** The check after the request could neither open the source nor prove it gone. */
    UNVERIFIED(ImportErrorCodes.DELETE_UNVERIFIED),

    /** Not offered: the source is not a MediaStore item the app can ask to delete (D1). */
    UNSUPPORTED(ImportErrorCodes.DELETE_UNSUPPORTED),

    /** Not offered: the source no longer opens (D4). */
    SOURCE_GONE(ImportErrorCodes.SOURCE_GONE),

    /** Not offered: the copy already in the vault failed the full re-read (D6). */
    COPY_UNVERIFIED(ImportErrorCodes.VALIDATION_FAILED),

    /** Not offered: the registration committed but the import could not finish normally. */
    NOT_OFFERED(null),

    /** The vault locked while the offer was open; the next unlock closes the row (D5). */
    LOCKED(null),

    /** The vault locked while the system dialog was open; the next unlock checks the source (D5). */
    LOCKED_DURING_DELETION(null),
}

/** The original of an imported item, as shown in the result dialog (ADR 0012, D2). */
sealed interface OriginalState {
    /** "Excluir original" / "Manter original" can be chosen. */
    data object Offered : OriginalState

    /** Waiting for the system dialog and the check after it. */
    data object Deleting : OriginalState

    data class Settled(
        val outcome: OriginalOutcome,
    ) : OriginalState
}

/** Answer of the system delete dialog, as the UI saw it. */
enum class DeletionAnswer {
    /** `RESULT_OK`; does not prove the deletion (D4). */
    CONFIRMED,
    DECLINED,

    /** The dialog could not be launched. */
    NOT_SHOWN,
}

sealed interface ImportResult {
    /** Stored, validated and registered. */
    data class Imported(
        val itemId: String,
        val kind: MediaKind,
        val thumbnailName: String?,
        val original: OriginalState,
    ) : ImportResult

    /** The same content (SHA-256) was already in the vault; nothing new was stored (D5). */
    data class AlreadyInVault(
        val itemId: String,
        val kind: MediaKind,
        val thumbnailName: String?,
        val original: OriginalState,
    ) : ImportResult

    data class Failed(
        val reason: ImportFailure,
    ) : ImportResult

    /** Cancelled by the user before the item was registered. */
    data object Cancelled : ImportResult

    /** The vault locked during the import (D2): nothing was registered. */
    data object Interrupted : ImportResult
}

/** Thumbnail of the vault copy for the result preview (ADR 0013, D8), `null` without a copy. */
val ImportResult.thumbnail: ThumbnailRef?
    get() =
        when (this) {
            is ImportResult.Imported -> ThumbnailRef(itemId, kind, thumbnailName)
            is ImportResult.AlreadyInVault -> ThumbnailRef(itemId, kind, thumbnailName)
            else -> null
        }

/** The original's state for results with a vault copy, `null` otherwise. */
val ImportResult.original: OriginalState?
    get() =
        when (this) {
            is ImportResult.Imported -> original
            is ImportResult.AlreadyInVault -> original
            else -> null
        }

internal fun ImportResult.withOriginal(state: OriginalState): ImportResult =
    when (this) {
        is ImportResult.Imported -> copy(original = state)
        is ImportResult.AlreadyInVault -> copy(original = state)
        else -> this
    }

sealed interface ImportState {
    data object Idle : ImportState

    /**
     * One item of the batch is being imported (ADR 0020, D1); items run one after the other.
     *
     * @param totalBytes plaintext size when known (provider size while encrypting, written size while verifying).
     * @param cancellable `false` once the current item is being registered.
     * @param itemIndex 0-based position of the current item in the selection.
     * @param itemCount number of selected items.
     * @param stopRequested the user cancelled while the current item was being registered: the batch
     *   stops after it.
     */
    data class Running(
        val phase: ImportPhase,
        val processedBytes: Long,
        val totalBytes: Long?,
        val cancellable: Boolean,
        val itemIndex: Int = 0,
        val itemCount: Int = 1,
        val stopRequested: Boolean = false,
    ) : ImportState {
        /** Whether "Cancelar" does something: the current item can be cancelled, or items remain to be skipped. */
        val canCancel: Boolean get() = !stopRequested && (cancellable || itemIndex < itemCount - 1)
    }

    /** One result per selected item, in selection order. */
    data class Finished(
        val results: List<ImportResult>,
    ) : ImportState {
        constructor(result: ImportResult) : this(listOf(result))

        init {
            require(results.isNotEmpty()) { "A finished import has at least one result" }
        }

        /** The result of a single-item import (the first item of a batch). */
        val result: ImportResult get() = results.first()
    }
}

enum class StartResult {
    STARTED,

    /** Another import runs, the original of the last one is still being decided, or a vault deletion runs. */
    BUSY,

    /** The selection was made in an earlier session (the vault locked since) and is dropped (D3). */
    DISCARDED,
}

/** What the import UI needs (feature/mediaimport). [R] is the system delete request the UI launches. */
interface MediaImportGateway<R : Any> {
    val state: StateFlow<ImportState>

    /** Captured when the picker opens; `null` while locked. */
    fun selectionToken(): Long?

    /** Imports [uris] one after the other, in this order (ADR 0020, D1). */
    fun start(
        uris: List<String>,
        token: Long,
    ): StartResult

    fun start(
        uri: String,
        token: Long,
    ): StartResult = start(listOf(uri), token)

    /**
     * Cancels the batch: the current item is cancelled unless it is already
     * being registered (then the batch stops after it); items not started
     * are skipped. Items already imported stay in the vault.
     */
    fun cancel()

    /** Drops a finished result (the dialog was closed); ignored while the original is offered or being deleted. */
    fun dismissResult()

    /**
     * "Excluir original(is)" (ADR 0012, D2/D4; ADR 0020, D2): checks every
     * offered source again, moves the operations whose source still opens to
     * `ORIGINAL_DELETE_REQUESTED` and returns one system request for all of
     * them. `null` when there is nothing to launch (no offer, locked, or every
     * source settled without a dialog, e.g. gone).
     */
    suspend fun requestOriginalDeletion(): R?

    /** Result of the system dialog; checked against the source and dropped after a lock (D4/D5). */
    fun onDeletionAnswer(answer: DeletionAnswer)

    /**
     * "Manter original(is)": closes the offer (`ORIGINAL_KEPT` for every
     * offered item). A single-item result closes too; a batch summary stays.
     */
    fun keepOriginal()
}

/**
 * Imports one media item end to end (ADR 0011), application-scoped.
 *
 * Flow: operation `SELECTED` → `COPYING` (metadata, source opened, real
 * MIME type from the first bytes, D7) → `ENCRYPTING` ([VaultObjectStore.write]
 * encrypts, validates and renames) → `VERIFYING` (deduplication by SHA-256,
 * thumbnail, D1/D5) → one transaction with the item and
 * `READY_TO_DELETE_ORIGINAL`.
 *
 * Then the deletion of the original (ADR 0012): it is offered only when the
 * source maps to a MediaStore item (D1), a duplicate's existing copy passes a
 * full re-read (D6) and the source still opens (D4); otherwise the operation
 * ends in `ORIGINAL_REMAINS` with the reason. The offer belongs to the
 * session generation (D5): a lock drops it and the next unlock's
 * reconciliation closes the row. "Excluir original" moves the operation to
 * `ORIGINAL_DELETE_REQUESTED` before the system dialog; whatever the dialog
 * answers, the source is opened again: gone → `COMPLETED`, still there →
 * `ORIGINAL_REMAINS`.
 *
 * Batches (ADR 0020, D1/D2): the selected items run one after the other
 * through this same flow, each with its own operation created at its turn.
 * The deletion of the originals is offered once, at the end, for every item
 * that qualifies, as a single system request; each source is checked on its
 * own before and after it. The batch lives in memory only.
 *
 * Every lock cancels the import (D2): the temporary is deleted, objects
 * already renamed are deleted, the row is left for [reconcileOperations] at
 * the next unlock. Once the item registration has been attempted, files are
 * never deleted on failure: a committed row must keep its objects, and
 * unreferenced ones are removed by orphan maintenance (ADR 0010, D3).
 *
 * Nothing is logged; results carry no URI, name or path.
 */
class MediaImporter<H : AutoCloseable, R : Any>(
    private val session: VaultSession<H>,
    private val catalogOf: (H) -> ImportCatalog,
    private val store: VaultObjectStore,
    private val source: MediaSource,
    private val thumbnails: ThumbnailGenerator,
    private val deletion: OriginalDeletion<R>,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val progressStepBytes: Long = PROGRESS_STEP_BYTES,
) : MediaImportGateway<R>,
    ImportIdleGate {
    private enum class CancelReason { USER, LOCK }

    private class Active(
        val operationId: String,
        val generation: Long,
    )

    /** An item whose original can be deleted; [index] is its position in the results. */
    private class OfferEntry(
        val index: Int,
        val operationId: String,
        val sourceUri: String,
        val targetUri: String,
    )

    private enum class OfferPhase { OFFERED, DELETING }

    /**
     * The open offer to delete the originals of a finished batch (ADR 0012;
     * ADR 0020, D2); valid only in [generation]. Mutable fields are guarded
     * by [guard].
     */
    private class Offer(
        val generation: Long,
        val entries: List<OfferEntry>,
    ) {
        var phase = OfferPhase.OFFERED
        var lockWatcher: Job? = null

        /** The entries included in the system request. */
        var requested: List<OfferEntry> = emptyList()
    }

    private sealed interface OriginalCheck {
        data class Offerable(
            val targetUri: String,
        ) : OriginalCheck

        data class Refused(
            val outcome: OriginalOutcome,
        ) : OriginalCheck
    }

    private val guard = Any()
    private var job: Job? = null
    private var cancelReason: CancelReason? = null

    @Volatile
    private var active: Active? = null

    /** Set once the item is registered: a lock afterwards does not turn success into "interrupted". */
    @Volatile
    private var committedResult: ImportResult? = null

    /** The open offer; guarded by [guard]. */
    private var offer: Offer? = null

    /** Vault deletions in progress (ADR 0018, D4); [start] answers BUSY while any is held. Guarded by [guard]. */
    private var idleHolds = 0

    /** Set by [cancel] while the current item registers: the batch stops after it. Guarded by [guard]. */
    private var stopRequested = false

    /** Serializes operation creation with reconciliation, so the reconciler never closes a fresh row. */
    private val operationMutex = Mutex()

    private val mutableState = MutableStateFlow<ImportState>(ImportState.Idle)
    override val state: StateFlow<ImportState> = mutableState.asStateFlow()

    override fun selectionToken(): Long? =
        synchronized(guard) {
            if (session.isUnlocked.value) session.currentGeneration() else null
        }

    override fun start(
        uris: List<String>,
        token: Long,
    ): StartResult =
        synchronized(guard) {
            // Busy is decided by the published state: the job publishes its result as its last step.
            if (mutableState.value is ImportState.Running || offer != null || idleHolds > 0) return StartResult.BUSY
            if (uris.isEmpty()) return StartResult.DISCARDED
            if (!session.isUnlocked.value || session.currentGeneration() != token) return StartResult.DISCARDED
            val batch = uris.toList()
            cancelReason = null
            stopRequested = false
            committedResult = null
            mutableState.value =
                ImportState.Running(ImportPhase.COPYING, 0, null, cancellable = true, itemCount = batch.size)
            job = scope.launch(dispatcher) { execute(batch, token) }
            StartResult.STARTED
        }

    override fun holdIdle(): AutoCloseable? =
        synchronized(guard) {
            // A finished result may still carry the offer to delete a duplicate's original (ADR 0012, D6).
            if (mutableState.value !is ImportState.Idle || offer != null) return null
            idleHolds++
            val released = AtomicBoolean(false)
            AutoCloseable {
                if (released.compareAndSet(false, true)) synchronized(guard) { idleHolds-- }
            }
        }

    override fun cancel() {
        synchronized(guard) {
            val running = job ?: return
            val current = mutableState.value
            if (current !is ImportState.Running || !current.canCancel) return
            if (cancelReason == null) cancelReason = CancelReason.USER
            if (current.cancellable) {
                running.cancel()
            } else {
                // The current item is registering and must finish; the batch stops after it (D1).
                stopRequested = true
                mutableState.value = current.copy(stopRequested = true)
            }
        }
    }

    override fun dismissResult() {
        synchronized(guard) {
            if (mutableState.value !is ImportState.Finished || offer != null) return
            mutableState.value = ImportState.Idle
        }
    }

    override fun keepOriginal() {
        val kept =
            synchronized(guard) {
                val open = offer ?: return
                if (open.phase != OfferPhase.OFFERED) return
                closeOffer(open)
                val finished = mutableState.value as? ImportState.Finished
                if (finished == null || finished.results.size == 1) {
                    mutableState.value = ImportState.Idle
                } else {
                    open.entries.forEach { showOriginal(it.index, OriginalState.Settled(OriginalOutcome.KEPT)) }
                }
                open
            }
        scope.launch(dispatcher) {
            withOfferDatabase(kept) { operations ->
                kept.entries.forEach { entry ->
                    settleRow(operations, entry.operationId, ImportStatus.ORIGINAL_REMAINS, OriginalOutcome.KEPT)
                }
            }
        }
    }

    override suspend fun requestOriginalDeletion(): R? {
        val open =
            synchronized(guard) {
                val open = offer ?: return null
                if (open.phase != OfferPhase.OFFERED) return null
                open.phase = OfferPhase.DELETING
                open.entries.forEach { showOriginal(it.index, OriginalState.Deleting) }
                open
            }
        return withContext(dispatcher) {
            withOfferDatabase(open) { operations ->
                val requested = mutableListOf<OfferEntry>()
                for (entry in open.entries) {
                    // D4: each original is checked again right before the request.
                    if (source.probe(entry.sourceUri) != SourcePresence.PRESENT) {
                        settleRow(
                            operations,
                            entry.operationId,
                            ImportStatus.ORIGINAL_REMAINS,
                            OriginalOutcome.SOURCE_GONE,
                        )
                        settleEntry(open, entry, OriginalOutcome.SOURCE_GONE)
                        continue
                    }
                    try {
                        operations.transition(entry.operationId, ImportStatus.ORIGINAL_DELETE_REQUESTED)
                        requested += entry
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Left in READY_TO_DELETE_ORIGINAL; the next unlock closes it. Not requested without the state.
                        settleEntry(open, entry, OriginalOutcome.FAILED)
                    }
                }
                synchronized(guard) { open.requested = requested.toList() }
                if (requested.isEmpty()) {
                    finishOffer(open)
                    return@withOfferDatabase null
                }
                try {
                    // ADR 0020, D2: one system confirmation for every original of the batch.
                    deletion.createRequest(requested.map { it.targetUri })
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    checkAfterRequest(operations, open, DeletionAnswer.NOT_SHOWN)
                    null
                }
            }
        }
    }

    override fun onDeletionAnswer(answer: DeletionAnswer) {
        val open =
            synchronized(guard) {
                offer?.takeIf { it.phase == OfferPhase.DELETING }
            } ?: return
        scope.launch(dispatcher) {
            // D5: an answer that arrives after a lock is dropped; reconciliation checks the source.
            withOfferDatabase(open) { operations -> checkAfterRequest(operations, open, answer) }
        }
    }

    /**
     * Reconciles unfinished operations (D4), skipping the import in progress
     * in this session. Runs at every unlock.
     *
     * @return `false` if locked (nothing done).
     */
    suspend fun reconcileOperations(): Boolean {
        val handle = session.databaseOrNull() ?: return false
        operationMutex.withLock {
            val generation = session.currentGeneration()
            val current =
                buildSet {
                    active?.takeIf { it.generation == generation }?.let { add(it.operationId) }
                    synchronized(guard) { offer }
                        ?.takeIf { it.generation == generation }
                        ?.let { open -> open.entries.forEach { add(it.operationId) } }
                }
            ImportReconciler(catalogOf(handle).operations, source::probe).reconcile(current)
        }
        return true
    }

    /**
     * Runs the batch (ADR 0020, D1): items one after the other, each through
     * [importOnce]. A lock cancels the whole batch; the user's cancel stops it
     * (the current item is cancelled or, while registering, finishes first).
     * Items not reached are reported as cancelled or interrupted.
     */
    private suspend fun execute(
        uris: List<String>,
        generation: Long,
    ) {
        val results = ArrayList<ImportResult>(uris.size)
        val entries = mutableListOf<OfferEntry>()
        try {
            coroutineScope {
                val lockWatcher =
                    launch {
                        session.generations.first { it != generation }
                        synchronized(guard) { if (cancelReason == null) cancelReason = CancelReason.LOCK }
                        // The next unlock's reconciliation may close this row.
                        active = null
                        this@coroutineScope.cancel()
                    }
                try {
                    for (index in uris.indices) {
                        val stop =
                            synchronized(guard) {
                                if (stopRequested || cancelReason != null) {
                                    true
                                } else {
                                    committedResult = null
                                    mutableState.value =
                                        ImportState.Running(
                                            ImportPhase.COPYING,
                                            0,
                                            null,
                                            cancellable = true,
                                            itemIndex = index,
                                            itemCount = uris.size,
                                        )
                                    false
                                }
                            }
                        if (stop) break
                        val result = importOnce(uris[index], generation, index, entries)
                        results += result
                        committedResult = null
                        if (result is ImportResult.Interrupted) break
                    }
                } finally {
                    lockWatcher.cancel()
                }
            }
        } catch (e: CancellationException) {
            val reason = synchronized(guard) { cancelReason }
            // The item in progress when the batch was cancelled.
            results +=
                committedResult ?: when (reason) {
                    CancelReason.USER -> ImportResult.Cancelled
                    CancelReason.LOCK -> ImportResult.Interrupted
                    null -> throw e
                }
        }
        val skipped =
            if (results.lastOrNull() is ImportResult.Interrupted ||
                synchronized(guard) { cancelReason } == CancelReason.LOCK
            ) {
                ImportResult.Interrupted
            } else {
                ImportResult.Cancelled
            }
        while (results.size < uris.size) results += skipped
        synchronized(guard) {
            mutableState.value = ImportState.Finished(installOffer(results, entries, generation))
        }
    }

    /**
     * Opens one offer for every entry if the session is still the one the
     * batch ran in (D5); otherwise offered results become `LOCKED`. Under [guard].
     */
    private fun installOffer(
        results: List<ImportResult>,
        entries: List<OfferEntry>,
        generation: Long,
    ): List<ImportResult> {
        val offered = entries.filter { results[it.index].original == OriginalState.Offered }
        if (offered.isEmpty()) return results
        if (session.currentGeneration() != generation) {
            return results.map { result ->
                if (result.original == OriginalState.Offered) {
                    result.withOriginal(OriginalState.Settled(OriginalOutcome.LOCKED))
                } else {
                    result
                }
            }
        }
        val prepared = Offer(generation, offered)
        offer = prepared
        prepared.lockWatcher =
            scope.launch {
                session.generations.first { it != prepared.generation }
                synchronized(guard) {
                    if (offer !== prepared) return@synchronized
                    closeOffer(prepared)
                    prepared.entries.forEach { entry ->
                        val outcome =
                            when (originalAt(entry.index)) {
                                OriginalState.Offered -> OriginalOutcome.LOCKED
                                OriginalState.Deleting -> OriginalOutcome.LOCKED_DURING_DELETION
                                else -> null
                            }
                        if (outcome != null) showOriginal(entry.index, OriginalState.Settled(outcome))
                    }
                }
            }
        return results
    }

    /** Under [guard]. */
    private fun originalAt(index: Int): OriginalState? =
        (mutableState.value as? ImportState.Finished)?.results?.getOrNull(index)?.original

    /** Under [guard]. */
    private fun showOriginal(
        index: Int,
        state: OriginalState,
    ) {
        val current = mutableState.value as? ImportState.Finished ?: return
        val result = current.results.getOrNull(index) ?: return
        if (result.original == null) return
        mutableState.value =
            ImportState.Finished(current.results.toMutableList().also { it[index] = result.withOriginal(state) })
    }

    /** Under [guard]. */
    private fun closeOffer(open: Offer) {
        if (offer === open) offer = null
        open.lockWatcher?.cancel()
    }

    private fun settleEntry(
        open: Offer,
        entry: OfferEntry,
        outcome: OriginalOutcome,
    ) {
        synchronized(guard) {
            if (offer !== open) return
            showOriginal(entry.index, OriginalState.Settled(outcome))
        }
    }

    private fun finishOffer(open: Offer) {
        synchronized(guard) { closeOffer(open) }
    }

    /**
     * Runs [block] with the operations of the open database, under the
     * reconciliation mutex, only if the vault has not locked since [open]
     * was made (D5). `null` otherwise.
     */
    private suspend fun <T> withOfferDatabase(
        open: Offer,
        block: suspend (ImportOperationRepository) -> T?,
    ): T? =
        operationMutex.withLock {
            val handle = session.databaseOrNull()
            if (handle == null || session.currentGeneration() != open.generation) {
                null
            } else {
                block(catalogOf(handle).operations)
            }
        }

    /** D4: whatever the dialog answered, each source decides on its own (ADR 0020, D2). */
    private suspend fun checkAfterRequest(
        operations: ImportOperationRepository,
        open: Offer,
        answer: DeletionAnswer,
    ) {
        val requested = synchronized(guard) { if (offer !== open) return else open.requested }
        for (entry in requested) {
            val outcome =
                when (source.probe(entry.sourceUri)) {
                    SourcePresence.GONE -> {
                        OriginalOutcome.DELETED
                    }

                    SourcePresence.PRESENT -> {
                        if (answer == DeletionAnswer.DECLINED) OriginalOutcome.DECLINED else OriginalOutcome.FAILED
                    }

                    SourcePresence.UNKNOWN -> {
                        OriginalOutcome.UNVERIFIED
                    }
                }
            val status =
                if (outcome == OriginalOutcome.DELETED) ImportStatus.COMPLETED else ImportStatus.ORIGINAL_REMAINS
            // If this fails the row stays in ORIGINAL_DELETE_REQUESTED and the next unlock checks it again.
            settleRow(operations, entry.operationId, status, outcome)
            settleEntry(open, entry, outcome)
        }
        finishOffer(open)
    }

    /** Best effort: a row left behind is closed by the next unlock's reconciliation. */
    private suspend fun settleRow(
        operations: ImportOperationRepository,
        id: String,
        status: ImportStatus,
        outcome: OriginalOutcome,
    ) {
        try {
            operations.transition(id, status, errorCode = outcome.code)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Reconciled at the next unlock.
        }
    }

    private suspend fun importOnce(
        uri: String,
        generation: Long,
        index: Int,
        offerEntries: MutableList<OfferEntry>,
    ): ImportResult {
        val handle = session.databaseOrNull()
        val cipher = session.withKeys { it.objectCipher }
        if (handle == null || cipher == null || session.currentGeneration() != generation) {
            return ImportResult.Interrupted
        }
        val catalog = catalogOf(handle)
        val operations = catalog.operations
        val contentReservation = store.reserve(ObjectKind.CONTENT)
        val thumbnailReservation = store.reserve(ObjectKind.THUMBNAIL)
        // Objects that may exist under a final name and are not referenced by any row yet.
        val unreferenced = mutableListOf<ObjectReservation>()
        var operationId: String? = null
        var commitAttempted = false
        var kind: MediaKind? = null
        var thumbnailName: String? = null
        try {
            val id =
                operationMutex.withLock {
                    operations.create(uri).id.also { active = Active(it, generation) }
                }
            operationId = id
            operations.transition(id, ImportStatus.COPYING)
            val metadata = safeMetadata(uri)
            val stored: StoredObject
            val type: MediaType
            openSource(uri).use { input ->
                val header = ByteArray(MimeSniffer.HEADER_BYTES)
                val headerLength = readHeader(input, header)
                if (headerLength == 0) throw ImportFailedException(ImportFailure.UNSUPPORTED_TYPE)
                type = MimeSniffer.resolve(header, headerLength, metadata.mimeType)
                    ?: throw ImportFailedException(ImportFailure.UNSUPPORTED_TYPE)
                kind = type.kind
                operations.transition(id, ImportStatus.ENCRYPTING)
                publish(ImportPhase.ENCRYPTING, 0, metadata.sizeBytes)
                unreferenced += contentReservation
                val writeProgress = progressReporter(metadata.sizeBytes)
                stored =
                    store.write(contentReservation, cipher, metadata.sizeBytes, writeProgress) { out ->
                        out.write(header, 0, headerLength)
                        copySource(input, out)
                    }
            }
            operations.transition(id, ImportStatus.VERIFYING)
            publish(ImportPhase.VERIFYING, stored.plaintextSize, stored.plaintextSize)
            val sha256 = stored.sha256
            val existing = catalog.findByContentSha256(sha256)
            if (existing == null) {
                unreferenced += thumbnailReservation
                thumbnailName = writeThumbnail(uri, type.kind, cipher, thumbnailReservation)
            }
            enterCommit()
            val item =
                NewMediaItem(
                    folderId = null,
                    objectName = stored.name,
                    thumbnailName = thumbnailName,
                    contentSha256 = sha256,
                    mimeType = type.mimeType,
                    kind = type.kind,
                    fileSize = stored.plaintextSize,
                    originalDate = metadata.dateTaken,
                    durationMs = if (type.kind == MediaKind.VIDEO) metadata.durationMs else null,
                    width = metadata.width,
                    height = metadata.height,
                    encryptionVersion = VaultObjectFormat.CURRENT_VERSION,
                )
            commitAttempted = true
            val committed = withContext(NonCancellable) { catalog.commit(id, item) }
            // Until the offer is ready, a lock leaves the row in READY_TO_DELETE_ORIGINAL (D5).
            val locked = OriginalState.Settled(OriginalOutcome.LOCKED)
            val result =
                when (committed) {
                    is CommitResult.Added -> {
                        unreferenced.clear()
                        ImportResult.Imported(
                            committed.item.id,
                            committed.item.kind,
                            committed.item.thumbnailName,
                            locked,
                        )
                    }

                    is CommitResult.Duplicate -> {
                        // Not inserted: the new objects are referenced by nothing and go away now.
                        withContext(NonCancellable) { deleteObjects(unreferenced) }
                        unreferenced.clear()
                        ImportResult.AlreadyInVault(
                            committed.existing.id,
                            committed.existing.kind,
                            committed.existing.thumbnailName,
                            locked,
                        )
                    }
                }
            committedResult = result
            return when (val check = checkOriginal(uri, type.kind, committed, stored, cipher)) {
                is OriginalCheck.Offerable -> {
                    offerEntries += OfferEntry(index, id, uri, check.targetUri)
                    result.withOriginal(OriginalState.Offered)
                }

                is OriginalCheck.Refused -> {
                    withContext(NonCancellable) {
                        settleRow(operations, id, ImportStatus.ORIGINAL_REMAINS, check.outcome)
                    }
                    result.withOriginal(OriginalState.Settled(check.outcome))
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                if (!commitAttempted) deleteObjects(unreferenced)
                val userCancelled = synchronized(guard) { cancelReason == CancelReason.USER }
                if (userCancelled && !commitAttempted && session.currentGeneration() == generation) {
                    operationId?.let { failQuietly(operations, it, ImportErrorCodes.CANCELLED) }
                }
            }
            throw e
        } catch (e: Exception) {
            val interrupted = session.currentGeneration() != generation
            return withContext(NonCancellable) {
                if (!commitAttempted) deleteObjects(unreferenced)
                val id = operationId
                val registeredId = if (commitAttempted && id != null) registeredItem(operations, id) else null
                when {
                    interrupted -> {
                        ImportResult.Interrupted
                    }

                    id == null -> {
                        ImportResult.Failed(classify(e))
                    }

                    registeredId != null -> {
                        // The transaction committed although the call failed afterwards: no offer.
                        settleRow(operations, id, ImportStatus.ORIGINAL_REMAINS, OriginalOutcome.NOT_OFFERED)
                        ImportResult.Imported(
                            registeredId,
                            checkNotNull(kind),
                            thumbnailName,
                            OriginalState.Settled(OriginalOutcome.NOT_OFFERED),
                        )
                    }

                    else -> {
                        val failure = classify(e)
                        failQuietly(operations, id, failure.code)
                        ImportResult.Failed(failure)
                    }
                }
            }
        } finally {
            contentReservation.close()
            thumbnailReservation.close()
            if (active?.operationId == operationId) active = null
        }
    }

    /** From here on the user cannot cancel: the registration must complete or fail on its own. */
    private suspend fun enterCommit() {
        val job = currentCoroutineContext()[Job]
        synchronized(guard) {
            job?.ensureActive()
            val current = mutableState.value
            if (current is ImportState.Running) mutableState.value = current.copy(cancellable = false)
        }
    }

    private fun publish(
        phase: ImportPhase,
        processed: Long,
        total: Long?,
    ) {
        synchronized(guard) {
            val current = mutableState.value as? ImportState.Running ?: return
            mutableState.value = current.copy(phase = phase, processedBytes = processed, totalBytes = total)
        }
    }

    private fun progressReporter(declaredSize: Long?): WriteProgress {
        var encrypted = 0L
        var lastPhase: WritePhase? = null
        var lastBytes = 0L
        return WriteProgress { phase, bytes ->
            if (phase == WritePhase.ENCRYPTING) encrypted = bytes
            if (phase != lastPhase || bytes - lastBytes >= progressStepBytes) {
                lastPhase = phase
                lastBytes = bytes
                when (phase) {
                    WritePhase.ENCRYPTING -> publish(ImportPhase.ENCRYPTING, bytes, declaredSize)
                    WritePhase.VALIDATING -> publish(ImportPhase.VERIFYING, bytes, encrypted)
                }
            }
        }
    }

    private suspend fun writeThumbnail(
        uri: String,
        kind: MediaKind,
        cipher: VaultObjectCipher,
        reservation: ObjectReservation,
    ): String? {
        val bytes =
            try {
                thumbnails.generate(uri, kind)
            } catch (_: Exception) {
                null
            } ?: return null
        try {
            currentCoroutineContext().ensureActive()
            if (bytes.isEmpty() || bytes.size > MAX_THUMBNAIL_BYTES) return null
            return store.write(reservation, cipher, bytes.size.toLong()) { it.write(bytes) }.name
        } catch (_: StorageException) {
            // D1: a thumbnail that cannot be stored does not fail the import.
            return null
        } finally {
            bytes.fill(0)
        }
    }

    private fun safeMetadata(uri: String): SourceMetadata =
        try {
            source.metadata(uri)
        } catch (_: RuntimeException) {
            SourceMetadata()
        }

    private fun openSource(uri: String): InputStream =
        try {
            source.open(uri)
        } catch (_: IOException) {
            throw SourceUnavailableException()
        } catch (_: SecurityException) {
            throw SourceUnavailableException()
        }

    private fun readHeader(
        input: InputStream,
        header: ByteArray,
    ): Int {
        var filled = 0
        while (filled < header.size) {
            val count = readSource(input, header, filled, header.size - filled)
            if (count < 0) break
            filled += count
        }
        return filled
    }

    /** Copies the rest of the source; read errors become [SourceUnavailableException], write errors pass. */
    private fun copySource(
        input: InputStream,
        out: OutputStream,
    ) {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        try {
            while (true) {
                val count = readSource(input, buffer, 0, buffer.size)
                if (count < 0) break
                out.write(buffer, 0, count)
            }
        } finally {
            buffer.fill(0)
        }
    }

    private fun readSource(
        input: InputStream,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        try {
            input.read(buffer, offset, length)
        } catch (_: IOException) {
            throw SourceUnavailableException()
        } catch (_: SecurityException) {
            throw SourceUnavailableException()
        }

    private fun deleteObjects(reservations: List<ObjectReservation>) {
        reservations.forEach { store.delete(it.kind, it.name) }
    }

    /** The item registered by operation [id], or `null` if the transaction did not commit. */
    private suspend fun registeredItem(
        operations: ImportOperationRepository,
        id: String,
    ): String? =
        try {
            operations.get(id)?.takeIf { it.status == ImportStatus.READY_TO_DELETE_ORIGINAL }?.mediaItemId
        } catch (_: Exception) {
            null
        }

    /**
     * Whether the deletion of the original can be offered (ADR 0012): the
     * source maps to a MediaStore item (D1), a duplicate's existing copy is
     * re-read and decrypted entirely with a matching SHA-256 (D6), and the
     * source still opens (D4).
     */
    private suspend fun checkOriginal(
        uri: String,
        kind: MediaKind,
        committed: CommitResult,
        stored: StoredObject,
        cipher: VaultObjectCipher,
    ): OriginalCheck {
        val target =
            try {
                deletion.target(uri, kind)
            } catch (_: RuntimeException) {
                null
            } ?: return OriginalCheck.Refused(OriginalOutcome.UNSUPPORTED)
        if (committed is CommitResult.Duplicate && !existingCopyMatches(committed.existing, stored, cipher)) {
            return OriginalCheck.Refused(OriginalOutcome.COPY_UNVERIFIED)
        }
        if (source.probe(uri) != SourcePresence.PRESENT) return OriginalCheck.Refused(OriginalOutcome.SOURCE_GONE)
        return OriginalCheck.Offerable(target)
    }

    private suspend fun existingCopyMatches(
        existing: MediaItem,
        stored: StoredObject,
        cipher: VaultObjectCipher,
    ): Boolean {
        if (existing.status != MediaStatus.READY) return false
        return try {
            val digest = store.verify(ObjectKind.CONTENT, existing.objectName, cipher)
            digest.size == stored.plaintextSize && MessageDigest.isEqual(digest.sha256, stored.sha256)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun failQuietly(
        operations: ImportOperationRepository,
        id: String,
        code: ImportErrorCode,
    ) {
        try {
            operations.transition(id, ImportStatus.FAILED, errorCode = code)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Left unfinished; reconciled at the next unlock.
        }
    }

    private fun classify(error: Exception): ImportFailure =
        when (error) {
            is ImportFailedException -> error.reason
            is SourceUnavailableException -> ImportFailure.SOURCE_UNREADABLE
            is StorageException.StorageFull -> ImportFailure.STORAGE_FULL
            is StorageException.ValidationFailed -> ImportFailure.VALIDATION_FAILED
            is StorageException -> ImportFailure.STORAGE_ERROR
            else -> ImportFailure.INTERNAL_ERROR
        }

    private class ImportFailedException(
        val reason: ImportFailure,
    ) : Exception("Import failed")

    companion object {
        /** Thumbnails are WebP at 512 px; anything larger is not a thumbnail (same bound as the loader). */
        const val MAX_THUMBNAIL_BYTES = ThumbnailLoader.MAX_THUMBNAIL_BYTES
        const val PROGRESS_STEP_BYTES = 1024L * 1024
        private const val COPY_BUFFER_BYTES = 64 * 1024
    }
}
