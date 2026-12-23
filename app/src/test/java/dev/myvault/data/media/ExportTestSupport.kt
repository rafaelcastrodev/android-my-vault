package dev.myvault.data.media

import dev.myvault.core.storage.StorageException
import dev.myvault.domain.model.MediaKind
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * In-memory [SharedGallery]. Records every step in [events], refuses a second
 * pending item (the platform would hand out the same row) and runs the hooks
 * synchronously on the exporter's thread.
 */
class FakeSharedGallery(
    val events: MutableList<String> = mutableListOf(),
) : SharedGallery {
    class Item(
        val name: String,
        val mimeType: String,
        val kind: MediaKind,
    ) {
        @Volatile var bytes = ByteArray(0)

        @Volatile var pending = true
    }

    enum class Step { SPACE, INSERT, WRITE, OPEN, PUBLISH }

    val items = linkedMapOf<String, Item>()

    /** Thrown by the step while set. */
    val failures = mutableMapOf<Step, Exception>()

    /** Names already used up, like the platform after 32 duplicates. */
    val takenNames = mutableSetOf<String>()

    /** Runs after each block written to the item (0-based index of the item, bytes so far). */
    var onBlock: (Int, Int) -> Unit = { _, _ -> }

    /** What a re-read returns, given what was written. */
    var stored: (ByteArray) -> ByteArray = { it }

    var onLeftovers: () -> Unit = {}
    var onConfirm: (SharedCopy) -> Boolean = { true }
    private var next = 0

    val published: List<Item> get() = synchronized(items) { items.values.filterNot { it.pending } }
    val pending: List<Item> get() = synchronized(items) { items.values.filter { it.pending } }

    private fun step(
        step: Step,
        event: String,
    ) {
        record(event)
        failures[step]?.let { throw it }
    }

    private fun record(event: String) {
        synchronized(events) { events += event }
    }

    private fun item(copy: SharedCopy): Item =
        synchronized(items) { items[copy.reference] } ?: throw SharedGalleryException.Failed()

    override fun ensureSpace(bytes: Long) = step(Step.SPACE, "space")

    override fun insertPending(
        displayName: String,
        mimeType: String,
        kind: MediaKind,
    ): SharedCopy {
        step(Step.INSERT, "insert")
        if (displayName in takenNames) throw SharedGalleryException.NameTaken()
        check(pending.isEmpty()) { "two pending items" }
        val reference = "copy${next++}"
        synchronized(items) { items[reference] = Item(displayName, mimeType, kind) }
        return SharedCopy(reference)
    }

    override fun write(
        copy: SharedCopy,
        writer: (OutputStream) -> Unit,
    ) {
        step(Step.WRITE, "write")
        val item = item(copy)
        val index = synchronized(items) { items.keys.indexOf(copy.reference) }
        val buffer =
            object : ByteArrayOutputStream() {
                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) {
                    super.write(b, off, len)
                    item.bytes = toByteArray()
                    onBlock(index, size())
                }
            }
        writer(buffer)
        item.bytes = buffer.toByteArray()
    }

    override fun open(copy: SharedCopy): InputStream {
        step(Step.OPEN, "open")
        return ByteArrayInputStream(stored(item(copy).bytes))
    }

    override fun publish(copy: SharedCopy) {
        step(Step.PUBLISH, "publish")
        item(copy).pending = false
    }

    override fun confirm(
        copy: SharedCopy,
        size: Long,
    ): Boolean {
        record("confirm")
        val item = synchronized(items) { items[copy.reference] } ?: return false
        return onConfirm(copy) && !item.pending && item.bytes.size.toLong() == size
    }

    override fun delete(copy: SharedCopy): Boolean {
        record("delete")
        return synchronized(items) { items.remove(copy.reference) } != null
    }

    override fun deleteLeftovers() {
        record("leftovers")
        onLeftovers()
    }

    companion object {
        /** The failures the real gallery can produce, with the reason each one must be reported as. */
        val REASONS =
            listOf(
                SharedGalleryException.UnsupportedType() to ExportFailure.UNSUPPORTED_TYPE,
                SharedGalleryException.StorageFull() to ExportFailure.STORAGE_FULL,
                StorageException.StorageFull() to ExportFailure.STORAGE_FULL,
                StorageException.Io() to ExportFailure.GALLERY_ERROR,
                SharedGalleryException.Failed() to ExportFailure.GALLERY_ERROR,
                IllegalStateException("boom") to ExportFailure.INTERNAL_ERROR,
            )
    }
}

/** A [MediaExportGateway] that only records what the UI asked for. */
class FakeExportGateway : MediaExportGateway {
    override val state = MutableStateFlow<ExportState>(ExportState.Idle)
    var token: Long? = 0
    val started = mutableListOf<Triple<Set<String>, Boolean, Long>>()

    override fun sessionToken(): Long? = token

    override fun start(
        ids: Set<String>,
        removeAfter: Boolean,
        token: Long,
    ): Boolean {
        started += Triple(ids, removeAfter, token)
        return true
    }

    override fun cancel() = Unit

    override fun dismissResult() {
        state.value = ExportState.Idle
    }

    fun finish(
        exported: Set<String>,
        removed: Set<String> = emptySet(),
        requested: Int = exported.size,
    ) {
        state.value =
            ExportState.Finished(
                ExportReport(
                    requested = requested,
                    exported = exported.size,
                    failures =
                        if (requested > exported.size) {
                            mapOf(ExportFailure.UNREADABLE to requested - exported.size)
                        } else {
                            emptyMap()
                        },
                    stop = null,
                    removal = ExportRemoval.NotRequested,
                    exportedIds = exported,
                    removedIds = removed,
                ),
            )
    }
}
