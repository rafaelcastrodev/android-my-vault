package dev.myvault.data.media

import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.crypto.VaultObjectFormat
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.ObjectReservation
import dev.myvault.core.storage.StorageException
import dev.myvault.core.storage.StoredObject
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.core.storage.WritePhase
import dev.myvault.core.storage.WriteProgress
import dev.myvault.domain.model.ImportErrorCode
import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.NewMediaItem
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

sealed interface ImportResult {
    /** Stored, validated and registered; the original remains (M6 never deletes it). */
    data class Imported(
        val kind: MediaKind,
        val thumbnailName: String?,
    ) : ImportResult

    /** The same content (SHA-256) was already in the vault; nothing new was stored (D5). */
    data class AlreadyInVault(
        val kind: MediaKind,
        val thumbnailName: String?,
    ) : ImportResult

    data class Failed(
        val reason: ImportFailure,
    ) : ImportResult

    /** Cancelled by the user before the item was registered. */
    data object Cancelled : ImportResult

    /** The vault locked during the import (D2): nothing was registered. */
    data object Interrupted : ImportResult
}

sealed interface ImportState {
    data object Idle : ImportState

    /**
     * @param totalBytes plaintext size when known (provider size while encrypting, written size while verifying).
     * @param cancellable `false` once the item is being registered.
     */
    data class Running(
        val phase: ImportPhase,
        val processedBytes: Long,
        val totalBytes: Long?,
        val cancellable: Boolean,
    ) : ImportState

    data class Finished(
        val result: ImportResult,
    ) : ImportState
}

enum class StartResult {
    STARTED,

    /** Another import is in progress. */
    BUSY,

    /** The selection was made in an earlier session (the vault locked since) and is dropped (D3). */
    DISCARDED,
}

/** What the import UI needs (feature/import). */
interface MediaImportGateway {
    val state: StateFlow<ImportState>

    /** Captured when the picker opens; `null` while locked. */
    fun selectionToken(): Long?

    fun start(
        uri: String,
        token: Long,
    ): StartResult

    /** Cancels the running import, unless it is already registering the item. */
    fun cancel()

    /** Drops a finished result (the dialog was closed). */
    fun dismissResult()

    /** Decrypted thumbnail bytes, in memory, for the result preview (D8); `null` if unavailable or locked. */
    suspend fun readThumbnail(name: String): ByteArray?
}

/**
 * Imports one media item end to end (ADR 0011), application-scoped.
 *
 * Flow: operation `SELECTED` → `COPYING` (metadata, source opened, real
 * MIME type from the first bytes, D7) → `ENCRYPTING` ([VaultObjectStore.write]
 * encrypts, validates and renames) → `VERIFYING` (deduplication by SHA-256,
 * thumbnail, D1/D5) → one transaction with the item and
 * `READY_TO_DELETE_ORIGINAL` → `ORIGINAL_REMAINS` (source URI cleared). The
 * original is never deleted here (M7).
 *
 * Every lock cancels the import (D2): the temporary is deleted, objects
 * already renamed are deleted, the row is left for [reconcileOperations] at
 * the next unlock. Once the item registration has been attempted, files are
 * never deleted on failure: a committed row must keep its objects, and
 * unreferenced ones are removed by orphan maintenance (ADR 0010, D3).
 *
 * Nothing is logged; results carry no URI, name or path.
 */
class MediaImporter<H : AutoCloseable>(
    private val session: VaultSession<H>,
    private val catalogOf: (H) -> ImportCatalog,
    private val store: VaultObjectStore,
    private val source: MediaSource,
    private val thumbnails: ThumbnailGenerator,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val progressStepBytes: Long = PROGRESS_STEP_BYTES,
) : MediaImportGateway {
    private enum class CancelReason { USER, LOCK }

    private class Active(
        val operationId: String,
        val generation: Long,
    )

    private val guard = Any()
    private var job: Job? = null
    private var cancelReason: CancelReason? = null

    @Volatile
    private var active: Active? = null

    /** Set once the item is registered: a lock afterwards does not turn success into "interrupted". */
    @Volatile
    private var committedResult: ImportResult? = null

    /** Serializes operation creation with reconciliation, so the reconciler never closes a fresh row. */
    private val operationMutex = Mutex()

    private val mutableState = MutableStateFlow<ImportState>(ImportState.Idle)
    override val state: StateFlow<ImportState> = mutableState.asStateFlow()

    override fun selectionToken(): Long? =
        synchronized(guard) {
            if (session.isUnlocked.value) session.currentGeneration() else null
        }

    override fun start(
        uri: String,
        token: Long,
    ): StartResult =
        synchronized(guard) {
            // Busy is decided by the published state: the job publishes its result as its last step.
            if (mutableState.value is ImportState.Running) return StartResult.BUSY
            if (!session.isUnlocked.value || session.currentGeneration() != token) return StartResult.DISCARDED
            cancelReason = null
            committedResult = null
            mutableState.value = ImportState.Running(ImportPhase.COPYING, 0, null, cancellable = true)
            job = scope.launch(dispatcher) { execute(uri, token) }
            StartResult.STARTED
        }

    override fun cancel() {
        synchronized(guard) {
            val running = job ?: return
            val current = mutableState.value
            if (current !is ImportState.Running || !current.cancellable) return
            if (cancelReason == null) cancelReason = CancelReason.USER
            running.cancel()
        }
    }

    override fun dismissResult() {
        val current = mutableState.value
        if (current is ImportState.Finished) mutableState.compareAndSet(current, ImportState.Idle)
    }

    override suspend fun readThumbnail(name: String): ByteArray? =
        withContext(dispatcher) {
            if (!VaultStorageLayout.isValidName(name)) return@withContext null
            val cipher = session.withKeys { it.objectCipher } ?: return@withContext null
            try {
                store.openInputStream(ObjectKind.THUMBNAIL, name, cipher).use { readBounded(it, MAX_THUMBNAIL_BYTES) }
            } catch (_: IOException) {
                null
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
            val current = active?.takeIf { it.generation == session.currentGeneration() }?.operationId
            ImportReconciler(catalogOf(handle).operations).reconcile(current)
        }
        return true
    }

    private suspend fun execute(
        uri: String,
        generation: Long,
    ) {
        val result =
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
                        importOnce(uri, generation)
                    } finally {
                        lockWatcher.cancel()
                    }
                }
            } catch (e: CancellationException) {
                val reason = synchronized(guard) { cancelReason }
                committedResult ?: when (reason) {
                    CancelReason.USER -> ImportResult.Cancelled
                    CancelReason.LOCK -> ImportResult.Interrupted
                    null -> throw e
                }
            }
        synchronized(guard) { mutableState.value = ImportState.Finished(result) }
    }

    private suspend fun importOnce(
        uri: String,
        generation: Long,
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
            val result =
                when (committed) {
                    is CommitResult.Added -> {
                        unreferenced.clear()
                        ImportResult.Imported(committed.item.kind, committed.item.thumbnailName)
                    }

                    is CommitResult.Duplicate -> {
                        // Not inserted: the new objects are referenced by nothing and go away now.
                        withContext(NonCancellable) { deleteObjects(unreferenced) }
                        ImportResult.AlreadyInVault(committed.existing.kind, committed.existing.thumbnailName)
                    }
                }
            committedResult = result
            withContext(NonCancellable) { finishOriginalRemains(operations, id) }
            return result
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
                when {
                    interrupted -> {
                        ImportResult.Interrupted
                    }

                    id == null -> {
                        ImportResult.Failed(classify(e))
                    }

                    commitAttempted && registered(operations, id) -> {
                        // The transaction committed although the call failed afterwards.
                        finishOriginalRemains(operations, id)
                        ImportResult.Imported(checkNotNull(kind), thumbnailName)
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
            val cancellable = (mutableState.value as? ImportState.Running)?.cancellable ?: true
            mutableState.value = ImportState.Running(phase, processed, total, cancellable)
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

    private suspend fun registered(
        operations: ImportOperationRepository,
        id: String,
    ): Boolean =
        try {
            operations.get(id)?.status == ImportStatus.READY_TO_DELETE_ORIGINAL
        } catch (_: Exception) {
            false
        }

    /** Best effort: if this fails, the next unlock's reconciliation does it (D4). */
    private suspend fun finishOriginalRemains(
        operations: ImportOperationRepository,
        id: String,
    ) {
        try {
            operations.transition(id, ImportStatus.ORIGINAL_REMAINS)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Left in READY_TO_DELETE_ORIGINAL.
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
        /** Thumbnails are WebP at 512 px; anything larger is not a thumbnail. */
        const val MAX_THUMBNAIL_BYTES = 4 * 1024 * 1024
        const val PROGRESS_STEP_BYTES = 1024L * 1024
        private const val COPY_BUFFER_BYTES = 64 * 1024

        /** Reads at most [limit] bytes; `null` if the stream is longer. */
        internal fun readBounded(
            input: InputStream,
            limit: Int,
        ): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > limit) return null
                out.write(buffer, 0, count)
            }
            return out.toByteArray()
        }
    }
}
