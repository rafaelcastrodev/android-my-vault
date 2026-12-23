package dev.myvault.data.media

import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.ObjectDigest
import dev.myvault.core.storage.StorageException
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.repository.MediaRepository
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
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Clock
import kotlin.coroutines.cancellation.CancellationException

enum class ExportPhase {
    COPYING,

    /** Re-reading the copy, or checking the published copies before the removal. */
    VERIFYING,

    /** Deleting the exported items from the vault; cannot be cancelled. */
    REMOVING,
}

/** Why an item was not exported; it stays in the vault in every case. */
enum class ExportFailure {
    /** The vault copy is missing, damaged or gone. */
    UNREADABLE,
    UNSUPPORTED_TYPE,
    STORAGE_FULL,

    /** The bytes written differ from the vault's or from the hash recorded at import. */
    VALIDATION_FAILED,

    /** MediaStore refused or failed. */
    GALLERY_ERROR,
    INTERNAL_ERROR,
}

/** Why a batch ended before its last step. */
enum class ExportStop { CANCELLED, LOCKED }

/** What happened to the exported items in the vault (ADR 0021, E4). */
sealed interface ExportRemoval {
    /** "Manter no Vault". */
    data object NotRequested : ExportRemoval

    /** Requested, but the batch stopped first: nothing was removed. */
    data object Interrupted : ExportRemoval

    /**
     * @param unconfirmed exported items kept because their copy no longer passed the check before the removal.
     * @param filesPending see [MediaDeletionResult.Deleted].
     */
    data class Done(
        val count: Int,
        val unconfirmed: Int,
        val filesPending: Boolean,
    ) : ExportRemoval

    /** The importer is not idle; the copies were made and nothing was removed. */
    data object ImportBusy : ExportRemoval

    /** The deletion failed; the copies were made and nothing was removed. */
    data object Failed : ExportRemoval
}

/**
 * Result of a batch. The id sets are for the screens only (selection, next
 * photo), are empty once the vault locked and never reach [toString].
 */
data class ExportReport(
    val requested: Int,
    val exported: Int,
    val failures: Map<ExportFailure, Int>,
    val stop: ExportStop?,
    val removal: ExportRemoval,
    val exportedIds: Set<String> = emptySet(),
    val removedIds: Set<String> = emptySet(),
) {
    /** Items the batch did not get to finish. */
    val notReached: Int get() = requested - exported - failures.values.sum()

    override fun toString(): String =
        "ExportReport(requested=$requested, exported=$exported, failures=$failures, stop=$stop, removal=$removal)"
}

sealed interface ExportState {
    data object Idle : ExportState

    /** @param itemIndex 0-based position of the current item. */
    data class Running(
        val phase: ExportPhase,
        val processedBytes: Long,
        val totalBytes: Long?,
        val itemIndex: Int,
        val itemCount: Int,
        val cancellable: Boolean = true,
    ) : ExportState

    data class Finished(
        val report: ExportReport,
    ) : ExportState
}

/** What the export UI needs (feature/export). */
interface MediaExportGateway {
    val state: StateFlow<ExportState>

    /** Captured when the confirmation opens; `null` while locked. */
    fun sessionToken(): Long?

    /**
     * Exports [ids] in order and, with [removeAfter], removes from the vault
     * those that were published and confirmed. `false` if nothing started:
     * an export is running, or the vault locked since [token] was taken.
     */
    fun start(
        ids: Set<String>,
        removeAfter: Boolean,
        token: Long,
    ): Boolean

    /** Stops the batch: the pending copy is deleted, published ones stay, nothing is removed from the vault. */
    fun cancel()

    fun dismissResult()
}

/**
 * Exports vault items to the device's gallery (ADR 0021), application-scoped.
 *
 * Items run one after the other, each as: status and free space → pending
 * item → decrypted copy, hashed and synced → the written file read back and
 * compared (size and SHA-256) with what the vault produced and with the hash
 * recorded at import → published. Anything that fails or is cancelled before
 * the publication deletes the pending item. The plaintext exists only in
 * memory buffers and in that item.
 *
 * The removal runs at the end, only for a batch that was not stopped and
 * only for copies that are still published, open and have the right size
 * (E4), through [MediaDeleter]. Once the deletion starts it runs to its end.
 *
 * A lock cancels the export (E5). Cancellation is cooperative: the reference
 * to the content key goes away when the current block ends.
 *
 * Pending items left by a process that died are deleted when this object is
 * created, and no item is created before that finishes. Nothing is logged.
 */
class MediaExporter<H : AutoCloseable>(
    private val session: VaultSession<H>,
    private val mediaOf: (H) -> MediaRepository,
    private val store: VaultObjectStore,
    private val gallery: SharedGallery,
    private val naming: ExportNaming,
    private val deleter: MediaDeleter,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = Clock.systemUTC(),
    private val progressStepBytes: Long = PROGRESS_STEP_BYTES,
) : MediaExportGateway {
    private class Published(
        val copy: SharedCopy,
        val size: Long,
    )

    /** Outcome of the batch so far; written only by the export's coroutine. */
    private class Batch {
        val published = linkedMapOf<String, Published>()
        val failures = sortedMapOf<ExportFailure, Int>()
        var removal: ExportRemoval? = null
        var removedIds: Set<String> = emptySet()

        /** Every step ran: a later cancellation or lock changes nothing. */
        var completed = false
    }

    private class ExportFailedException(
        val reason: ExportFailure,
    ) : Exception("Export failed")

    private val guard = Any()
    private var job: Job? = null

    /** Why the running batch was cancelled; guarded by [guard]. */
    private var stop: ExportStop? = null

    private val mutableState = MutableStateFlow<ExportState>(ExportState.Idle)
    override val state: StateFlow<ExportState> = mutableState.asStateFlow()

    private val cleanup: Job = scope.launch(dispatcher) { gallery.deleteLeftovers() }

    init {
        // A result still on screen when the vault locks keeps its counts and loses its ids.
        scope.launch(dispatcher) { session.generations.drop(1).collect { forgetIds() } }
    }

    override fun sessionToken(): Long? =
        synchronized(guard) {
            if (session.isUnlocked.value) session.currentGeneration() else null
        }

    override fun start(
        ids: Set<String>,
        removeAfter: Boolean,
        token: Long,
    ): Boolean =
        synchronized(guard) {
            if (ids.isEmpty() || mutableState.value is ExportState.Running) return false
            if (!session.isUnlocked.value || session.currentGeneration() != token) return false
            val batch = ids.toList()
            stop = null
            mutableState.value = ExportState.Running(ExportPhase.COPYING, 0, null, itemIndex = 0, batch.size)
            job = scope.launch(dispatcher) { execute(batch, removeAfter, token) }
            true
        }

    override fun cancel() {
        synchronized(guard) {
            val current = mutableState.value
            if (current !is ExportState.Running || !current.cancellable) return
            if (stop == null) stop = ExportStop.CANCELLED
            job?.cancel()
        }
    }

    override fun dismissResult() {
        synchronized(guard) {
            if (mutableState.value is ExportState.Finished) mutableState.value = ExportState.Idle
        }
    }

    private fun forgetIds() {
        synchronized(guard) {
            val finished = mutableState.value as? ExportState.Finished ?: return
            mutableState.value =
                ExportState.Finished(finished.report.copy(exportedIds = emptySet(), removedIds = emptySet()))
        }
    }

    private suspend fun execute(
        ids: List<String>,
        removeAfter: Boolean,
        generation: Long,
    ) {
        val batch = Batch()
        try {
            coroutineScope {
                val lockWatcher =
                    launch {
                        session.generations.first { it != generation }
                        synchronized(guard) { if (stop == null) stop = ExportStop.LOCKED }
                        this@coroutineScope.cancel()
                    }
                try {
                    cleanup.join()
                    run(ids, removeAfter, generation, batch)
                } finally {
                    lockWatcher.cancel()
                }
            }
        } catch (e: CancellationException) {
            if (synchronized(guard) { stop } == null) throw e
        }
        synchronized(guard) { mutableState.value = ExportState.Finished(report(ids, removeAfter, generation, batch)) }
    }

    /** Under [guard]. */
    private fun report(
        ids: List<String>,
        removeAfter: Boolean,
        generation: Long,
        batch: Batch,
    ): ExportReport {
        val open = session.currentGeneration() == generation
        return ExportReport(
            requested = ids.size,
            exported = batch.published.size,
            failures = batch.failures.toMap(),
            stop = if (batch.completed) null else stop,
            removal =
                batch.removal ?: if (removeAfter) ExportRemoval.Interrupted else ExportRemoval.NotRequested,
            exportedIds = if (open) batch.published.keys.toSet() else emptySet(),
            removedIds = if (open) batch.removedIds else emptySet(),
        )
    }

    private suspend fun run(
        ids: List<String>,
        removeAfter: Boolean,
        generation: Long,
        batch: Batch,
    ) {
        val job = checkNotNull(currentCoroutineContext()[Job])
        val handle = session.databaseOrNull()
        val cipher = session.withKeys { it.objectCipher }
        stopIfLocked(generation)
        if (handle == null || cipher == null) throw CancellationException("Locked")
        val media = mediaOf(handle)
        ids.forEachIndexed { index, id ->
            job.ensureActive()
            publishState(ExportState.Running(ExportPhase.COPYING, 0, null, index, ids.size))
            try {
                batch.published[id] = export(find(media, id), cipher, generation, job)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A lock closes the database and may surface as any failure before the watcher runs.
                stopIfLocked(generation)
                batch.failures.merge(classify(e), 1, Int::plus)
            }
        }
        if (removeAfter) {
            remove(media, generation, batch, job)
        } else {
            batch.completed = true
        }
    }

    private suspend fun find(
        media: MediaRepository,
        id: String,
    ): MediaItem =
        media.get(id)?.takeIf { it.status == MediaStatus.READY }
            ?: throw ExportFailedException(ExportFailure.UNREADABLE)

    /**
     * One item, from the pending row to the publication. Blocking and without
     * suspension points, so the pending row is always deleted on the way out.
     */
    private fun export(
        item: MediaItem,
        cipher: VaultObjectCipher,
        generation: Long,
        job: Job,
    ): Published {
        gallery.ensureSpace(item.fileSize)
        job.ensureActive()
        val copy = insertPending(item)
        var published = false
        try {
            val source = copyFromVault(item, cipher, copy, job)
            val written = readBack(copy, source.size, job)
            val intact =
                written.size == source.size &&
                    MessageDigest.isEqual(written.sha256, source.sha256) &&
                    item.contentSha256?.matches(source.sha256) != false
            if (!intact) throw ExportFailedException(ExportFailure.VALIDATION_FAILED)
            stopIfLocked(generation)
            job.ensureActive()
            gallery.publish(copy)
            published = true
            return Published(copy, source.size)
        } finally {
            if (!published) gallery.delete(copy)
        }
    }

    private fun insertPending(item: MediaItem): SharedCopy {
        val now = clock.instant()
        repeat(NAME_ATTEMPTS) { attempt ->
            val name =
                naming.displayName(item, now, attempt)
                    ?: throw ExportFailedException(ExportFailure.UNSUPPORTED_TYPE)
            try {
                return gallery.insertPending(name, item.mimeType, item.kind)
            } catch (_: SharedGalleryException.NameTaken) {
                // Next series of names.
            }
        }
        throw ExportFailedException(ExportFailure.GALLERY_ERROR)
    }

    private fun copyFromVault(
        item: MediaItem,
        cipher: VaultObjectCipher,
        copy: SharedCopy,
        job: Job,
    ): ObjectDigest =
        fromVault { store.openInputStream(ObjectKind.CONTENT, item.objectName, cipher) }.use { input ->
            lateinit var digest: ObjectDigest
            gallery.write(copy) { output ->
                digest = transfer(input, output, ExportPhase.COPYING, item.fileSize, job, ::fromVault)
            }
            digest
        }

    private fun readBack(
        copy: SharedCopy,
        size: Long,
        job: Job,
    ): ObjectDigest = gallery.open(copy).use { transfer(it, null, ExportPhase.VERIFYING, size, job) { read -> read() } }

    /** Reads [input] to its end in blocks, hashing, reporting progress and copying to [output] when given. */
    private fun transfer(
        input: InputStream,
        output: OutputStream?,
        phase: ExportPhase,
        total: Long,
        job: Job,
        reading: (() -> Int) -> Int,
    ): ObjectDigest {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        var size = 0L
        var reported = 0L
        progress(phase, 0, total)
        try {
            while (true) {
                job.ensureActive()
                val count = reading { input.read(buffer) }
                if (count < 0) break
                output?.write(buffer, 0, count)
                digest.update(buffer, 0, count)
                size += count
                if (size - reported >= progressStepBytes) {
                    reported = size
                    progress(phase, size, total)
                }
            }
        } finally {
            buffer.fill(0)
        }
        return ObjectDigest(size, digest.digest())
    }

    /** Separates a failure of the vault copy from one of the gallery's file. */
    private fun <T> fromVault(read: () -> T): T =
        try {
            read()
        } catch (_: IOException) {
            throw ExportFailedException(ExportFailure.UNREADABLE)
        }

    /** E4: checks every published copy again, then deletes the confirmed items in one go. */
    private suspend fun remove(
        media: MediaRepository,
        generation: Long,
        batch: Batch,
        job: Job,
    ) {
        progress(ExportPhase.VERIFYING, 0, null)
        val confirmed =
            batch.published
                .filterValues {
                    job.ensureActive()
                    gallery.confirm(it.copy, it.size)
                }.keys
                .toSet()
        synchronized(guard) {
            // From here on neither the user nor a lock stops the removal.
            stopIfLocked(generation)
            job.ensureActive()
            val current = mutableState.value
            if (current is ExportState.Running) {
                mutableState.value = current.copy(phase = ExportPhase.REMOVING, cancellable = false)
            }
        }
        withContext(NonCancellable) {
            batch.removal =
                when (val result = deleter.delete(media, confirmed)) {
                    is MediaDeletionResult.Deleted -> {
                        batch.removedIds = confirmed
                        ExportRemoval.Done(
                            count = result.count,
                            unconfirmed = batch.published.size - confirmed.size,
                            filesPending = result.filesPending,
                        )
                    }

                    MediaDeletionResult.ImportBusy -> {
                        ExportRemoval.ImportBusy
                    }

                    MediaDeletionResult.Failed -> {
                        ExportRemoval.Failed
                    }
                }
            batch.completed = true
        }
    }

    /** Stops the batch when the vault locked, even if the watcher has not run yet. */
    private fun stopIfLocked(generation: Long) {
        if (session.currentGeneration() == generation) return
        synchronized(guard) { if (stop == null) stop = ExportStop.LOCKED }
        throw CancellationException("Locked")
    }

    private fun publishState(running: ExportState.Running) {
        synchronized(guard) { mutableState.value = running }
    }

    private fun progress(
        phase: ExportPhase,
        processed: Long,
        total: Long?,
    ) {
        synchronized(guard) {
            val current = mutableState.value as? ExportState.Running ?: return
            mutableState.value = current.copy(phase = phase, processedBytes = processed, totalBytes = total)
        }
    }

    private fun classify(error: Exception): ExportFailure =
        when (error) {
            is ExportFailedException -> error.reason
            is SharedGalleryException.UnsupportedType -> ExportFailure.UNSUPPORTED_TYPE
            is SharedGalleryException.StorageFull, is StorageException.StorageFull -> ExportFailure.STORAGE_FULL
            is IOException -> ExportFailure.GALLERY_ERROR
            else -> ExportFailure.INTERNAL_ERROR
        }

    private companion object {
        const val PROGRESS_STEP_BYTES = 1024L * 1024
        const val BUFFER_BYTES = 64 * 1024

        /** Series of names tried; each holds 32 items of the same second. */
        const val NAME_ATTEMPTS = 20
    }
}
