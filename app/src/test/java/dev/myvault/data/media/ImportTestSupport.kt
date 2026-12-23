package dev.myvault.data.media

import dev.myvault.domain.model.ImportErrorCode
import dev.myvault.domain.model.ImportOperation
import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.repository.ImportOperationRepository
import dev.myvault.domain.usecase.FakeFolderRepository
import dev.myvault.domain.usecase.FakeImportOperationRepository
import dev.myvault.domain.usecase.FakeMediaRepository
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The "database" shared by every session of a test; one [FakeHandle] per unlock. */
class CatalogData {
    val operations = FakeImportOperationRepository()
    val media = FakeMediaRepository(FakeFolderRepository())
    val history = linkedMapOf<String, MutableList<ImportStatus>>()

    /** Pre-commit lookup sees nothing: the duplicate is only found inside the transaction. */
    @Volatile
    var hidePrecheck = false

    @Volatile
    var commitFailure: Exception? = null

    @Volatile
    var commitCalls = 0

    /** Runs inside [FakeImportCatalog.commit] before anything else (blocks the registration in tests). */
    @Volatile
    var commitHook: (() -> Unit)? = null
}

class FakeHandle(
    val data: CatalogData,
) : AutoCloseable {
    @Volatile
    var closed = false
        private set

    override fun close() {
        closed = true
    }
}

/** In-memory [ImportCatalog]; every call fails once its handle is closed, like a closed database. */
class FakeImportCatalog(
    private val handle: FakeHandle,
) : ImportCatalog {
    private val data = handle.data
    private val lock = Any()

    private fun ensureOpen() = check(!handle.closed) { "database closed" }

    override val operations: ImportOperationRepository =
        object : ImportOperationRepository {
            override suspend fun create(sourceUri: String): ImportOperation =
                synchronized(lock) {
                    ensureOpen()
                    kotlinx.coroutines.runBlocking { data.operations.create(sourceUri) }.also {
                        data.history[it.id] = mutableListOf(ImportStatus.SELECTED)
                    }
                }

            override suspend fun get(id: String): ImportOperation? =
                synchronized(lock) {
                    ensureOpen()
                    data.operations.operations[id]
                }

            override suspend fun transition(
                id: String,
                to: ImportStatus,
                mediaItemId: String?,
                errorCode: ImportErrorCode?,
            ): ImportOperation =
                synchronized(lock) {
                    ensureOpen()
                    kotlinx.coroutines.runBlocking { data.operations.transition(id, to, mediaItemId, errorCode) }.also {
                        data.history.getValue(id) += to
                    }
                }

            override suspend fun listUnfinished(
                afterId: String,
                limit: Int,
            ): List<ImportOperation> =
                synchronized(lock) {
                    ensureOpen()
                    kotlinx.coroutines.runBlocking { data.operations.listUnfinished(afterId, limit) }
                }

            override suspend fun clearTerminalSourceUris(): Int =
                synchronized(lock) {
                    ensureOpen()
                    kotlinx.coroutines.runBlocking { data.operations.clearTerminalSourceUris() }
                }
        }

    override suspend fun findByContentSha256(sha256: ByteArray): MediaItem? {
        ensureOpen()
        return if (data.hidePrecheck) null else data.media.findByContentSha256(sha256)
    }

    override suspend fun commit(
        operationId: String,
        item: NewMediaItem,
    ): CommitResult {
        ensureOpen()
        data.commitHook?.invoke()
        data.commitCalls++
        data.commitFailure?.let { throw it }
        val existing = data.media.findByContentSha256(checkNotNull(item.contentSha256))
        val result =
            if (existing !=
                null
            ) {
                CommitResult.Duplicate(existing)
            } else {
                CommitResult.Added(data.media.add(item))
            }
        val linked =
            when (result) {
                is CommitResult.Added -> result.item.id
                is CommitResult.Duplicate -> result.existing.id
            }
        operations.transition(operationId, ImportStatus.READY_TO_DELETE_ORIGINAL, mediaItemId = linked)
        return result
    }
}

class FakeMediaSource : MediaSource {
    class Entry(
        val metadata: SourceMetadata,
        val open: () -> InputStream,
    )

    val entries = linkedMapOf<String, Entry>()

    /** Overrides [probe]; otherwise a source is present while it has an entry. */
    val presence = linkedMapOf<String, SourcePresence>()
    val probes = mutableListOf<String>()

    override fun metadata(uri: String): SourceMetadata = entries[uri]?.metadata ?: SourceMetadata()

    override fun open(uri: String): InputStream = entries[uri]?.open?.invoke() ?: throw SourceUnavailableException()

    override fun probe(uri: String): SourcePresence {
        synchronized(probes) { probes += uri }
        return presence[uri] ?: if (uri in entries) SourcePresence.PRESENT else SourcePresence.GONE
    }
}

/** Deletable sources are those in [targets]; requests are strings. */
class FakeOriginalDeletion : OriginalDeletion<String> {
    val targets = linkedMapOf<String, String>()

    /** Every target URI ever requested, flattened. */
    val requests = mutableListOf<String>()

    /** One entry per system request (ADR 0020, D2: one request per batch). */
    val batches = mutableListOf<List<String>>()

    @Volatile
    var createFailure: RuntimeException? = null

    override fun target(
        sourceUri: String,
        kind: dev.myvault.domain.model.MediaKind,
    ): String? = targets[sourceUri]

    override fun createRequest(targetUris: List<String>): String {
        createFailure?.let { throw it }
        synchronized(requests) {
            requests += targetUris
            batches += targetUris.toList()
        }
        return "request:" + targetUris.joinToString(",")
    }
}

/** Serves [data], blocking once at [gateAt] until [release]; [reached] opens when it blocks. */
class GatedInputStream(
    private val data: ByteArray,
    private val gateAt: Int,
) : InputStream() {
    val reached = CountDownLatch(1)
    val release = CountDownLatch(1)
    private var position = 0
    private var passed = false

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (position >= gateAt && !passed) {
            reached.countDown()
            if (!release.await(30, TimeUnit.SECONDS)) throw IOException("gate timeout")
            passed = true
        }
        if (position >= data.size) return -1
        val limit = if (passed) data.size else minOf(data.size, gateAt)
        val count = minOf(len, limit - position)
        System.arraycopy(data, position, b, off, count)
        position += count
        return count
    }
}
