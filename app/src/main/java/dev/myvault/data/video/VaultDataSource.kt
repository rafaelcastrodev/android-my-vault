package dev.myvault.data.video

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.VaultObjectStore
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

/**
 * Plaintext reads of one encrypted video (ADR 0005, option A; ADR 0016).
 *
 * Every [open] takes a new seekable channel from [openChannel]; positions and
 * the size are plaintext offsets, and the Tink channel decrypts and
 * authenticates only the 64 KiB segments a read touches. [isOpen] is checked
 * before opening and before every read: once the vault locks, the channel is
 * closed and [VideoSessionClosedException] is thrown. Nothing is cached and no
 * file is written.
 *
 * Not thread-safe beyond what Media3 requires: open/read/close come from the
 * loading thread; [close] may also run from another thread and makes later
 * reads fail.
 */
@OptIn(UnstableApi::class)
class EncryptedVideoReader(
    private val openChannel: () -> SeekableByteChannel,
    private val isOpen: () -> Boolean,
) {
    @Volatile private var channel: SeekableByteChannel? = null
    private var remaining = 0L

    /**
     * Opens a new channel at [position] and returns how many bytes can be
     * read: the rest of the object, or [length] when set and smaller.
     *
     * @param length requested length, or [C.LENGTH_UNSET].
     * @throws DataSourceException with [PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE]
     *   when [position] is past the end.
     * @throws VideoSessionClosedException when the vault is locked.
     */
    fun open(
        position: Long,
        length: Long,
    ): Long {
        close()
        if (!isOpen()) throw VideoSessionClosedException()
        val opened = openChannel()
        try {
            val size = opened.size()
            if (position < 0 || position > size) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            opened.position(position)
            val available = size - position
            remaining = if (length == C.LENGTH_UNSET.toLong()) available else minOf(length, available)
            if (!isOpen()) throw VideoSessionClosedException()
            channel = opened
            return remaining
        } catch (e: Throwable) {
            opened.close()
            throw e
        }
    }

    /** Reads up to [length] bytes; returns [C.RESULT_END_OF_INPUT] at the end of the opened range. */
    fun read(
        target: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val current = channel ?: throw IOException("Video source not open")
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (!isOpen()) {
            close()
            throw VideoSessionClosedException()
        }
        val count = current.read(ByteBuffer.wrap(target, offset, minOf(length.toLong(), remaining).toInt()))
        // The object size is authenticated: an early end means the ciphertext changed under us.
        if (count < 0) throw EOFException()
        remaining -= count
        return count
    }

    val isChannelOpen: Boolean get() = channel?.isOpen == true

    /** Closes the current channel; idempotent. */
    fun close() {
        val current = channel
        channel = null
        remaining = 0
        current?.close()
    }
}

/**
 * Media3 [DataSource] over [EncryptedVideoReader]. Bound to one item: the
 * URI is opaque ([VaultDataSource.URI]) and carries no ID or physical name.
 */
@OptIn(UnstableApi::class)
class VaultDataSource(
    private val reader: EncryptedVideoReader,
) : BaseDataSource(false) {
    private var uri: Uri? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val length = reader.open(dataSpec.position, dataSpec.length)
        opened = true
        transferStarted(dataSpec)
        return length
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val count = reader.read(buffer, offset, length)
        if (count > 0) bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        try {
            reader.close()
        } finally {
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    /**
     * Creates one source per Media3 request, each with its own channel, for
     * the object [objectName] of the session [generation].
     */
    class Factory<H : AutoCloseable>(
        private val session: VaultSession<H>,
        private val store: VaultObjectStore,
        private val objectName: String,
        private val generation: Long,
        private val transferListener: TransferListener? = null,
    ) : DataSource.Factory {
        private fun isOpen(): Boolean = session.currentGeneration() == generation && session.isUnlocked.value

        override fun createDataSource(): DataSource =
            VaultDataSource(createReader()).also { source -> transferListener?.let(source::addTransferListener) }

        /** The reader behind each source: a new channel per open, gated by the session generation. */
        fun createReader(): EncryptedVideoReader =
            EncryptedVideoReader(
                openChannel = {
                    val cipher =
                        session.withKeys { keys ->
                            if (session.currentGeneration() == generation) keys.objectCipher else null
                        } ?: throw VideoSessionClosedException()
                    store.openSeekableChannel(ObjectKind.CONTENT, objectName, cipher)
                },
                isOpen = ::isOpen,
            )

        override fun toString(): String = "VaultDataSource.Factory"
    }

    companion object {
        /** The only URI handed to Media3: no item ID, no physical name. */
        const val URI = "vault://video"
    }
}
