package dev.myvault.core.storage

import androidx.annotation.WorkerThread
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.core.crypto.VaultObjectCipher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/**
 * Physical persistence of encrypted objects in the private vault directories
 * (ADR 0004, ADR 0010).
 *
 * Writing (D1): reserve a name ([reserve]) → check space (D2) → encrypt into
 * `tmp/<name>` while hashing the plaintext (SHA-256 and size) → `fsync` →
 * re-read and decrypt the whole temporary, comparing hash and size →
 * `rename` (`ATOMIC_MOVE`) into `objects/` or `thumbs/` → `fsync` of the
 * directory. A failure or cancellation at any step deletes the temporary,
 * so an interrupted write never produces a file under a final name.
 *
 * Nothing here logs, and errors never carry names or paths. Plaintext only
 * exists in memory buffers; no decrypted file is ever written.
 *
 * @param syncDirectory durability of renames (best effort, [FileSync]).
 * @param outputDecorator test hook between the encryptor and the file.
 */
class VaultObjectStore internal constructor(
    val layout: VaultStorageLayout,
    private val spacePolicy: SpacePolicy,
    private val errors: StorageErrorClassifier,
    private val activeNames: ActiveObjectNames,
    private val names: ObjectNameGenerator,
    private val dispatcher: CoroutineDispatcher,
    private val syncDirectory: (File) -> Unit,
    private val outputDecorator: (OutputStream) -> OutputStream,
) {
    constructor(
        layout: VaultStorageLayout,
        spacePolicy: SpacePolicy,
        errors: StorageErrorClassifier,
        activeNames: ActiveObjectNames,
        names: ObjectNameGenerator = ObjectNameGenerator(),
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(layout, spacePolicy, errors, activeNames, names, dispatcher, { FileSync.syncDirectory(it) }, { it })

    /**
     * Draws a fresh physical name and marks it active, so maintenance leaves
     * its files alone. Close the reservation only after the database
     * transaction that references the object (or after giving up on it).
     */
    fun reserve(kind: ObjectKind): ObjectReservation {
        while (true) {
            val name = names.next()
            if (activeNames.acquire(name)) return ObjectReservation(kind, name, activeNames)
        }
    }

    /**
     * Encrypts what [writer] produces into the object of [reservation] (D1).
     * [writer] runs on the IO dispatcher and must not close the stream.
     * Exceptions it throws that are not [StorageException] (for example a
     * failing source) propagate unchanged after the temporary is deleted.
     *
     * @param plaintextSize expected plaintext size for the space check, or `null` if unknown.
     * @param progress plaintext bytes encrypted, then validated, reported on the IO thread
     *   after each chunk (ADR 0011: import progress).
     * @return the plaintext SHA-256 and size, validated by decrypting the stored bytes.
     * @throws StorageException.StorageFull before writing (D2) or on ENOSPC.
     * @throws StorageException.ValidationFailed if the temporary does not decrypt to the same bytes.
     * @throws StorageException.Io for other file-system errors.
     */
    suspend fun write(
        reservation: ObjectReservation,
        cipher: VaultObjectCipher,
        plaintextSize: Long?,
        progress: WriteProgress? = null,
        writer: (OutputStream) -> Unit,
    ): StoredObject =
        withContext(dispatcher) {
            check(!reservation.isClosed) { "Reservation already released" }
            val job = currentCoroutineContext()[Job]
            val kind = reservation.kind
            val name = reservation.name
            spacePolicy.ensureSpace(plaintextSize?.let(cipher::ciphertextSizeUpperBound))
            layout.ensureDirectories()
            val temporary = layout.temporaryFile(name)
            val target = layout.objectFile(kind, name)
            if (temporary.exists() || target.exists()) throw StorageException.Io()
            var moved = false
            try {
                val written = writeTemporary(temporary, cipher, kind, name, job, progress, writer)
                validate(temporary, cipher, kind, name, written, job, progress)
                job?.ensureActive()
                try {
                    Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                } catch (_: IOException) {
                    throw StorageException.Io()
                }
                moved = true
                syncDirectory(layout.directoryFor(kind))
                StoredObject(kind, name, written.size, written.sha256)
            } finally {
                if (!moved) temporary.delete()
            }
        }

    /** Convenience over [write] that copies [source] until its end; [source] is not closed. */
    suspend fun write(
        reservation: ObjectReservation,
        cipher: VaultObjectCipher,
        plaintextSize: Long?,
        source: InputStream,
    ): StoredObject = write(reservation, cipher, plaintextSize, null) { out -> source.copyTo(out, BUFFER_SIZE) }

    /**
     * Sequential authenticated reading. Integrity errors surface as
     * `VaultCryptoException` from the returned stream, never as end of stream.
     *
     * @throws StorageException.ObjectMissing if the file does not exist.
     */
    @WorkerThread
    fun openInputStream(
        kind: ObjectKind,
        name: String,
        cipher: VaultObjectCipher,
    ): InputStream {
        val file = layout.objectFile(kind, name)
        val input =
            try {
                FileInputStream(file)
            } catch (_: FileNotFoundException) {
                throw if (file.exists()) StorageException.Io() else StorageException.ObjectMissing()
            }
        return openOrClose(input) { cipher.newDecryptingStream(input, kind, name) }
    }

    /**
     * Random-access authenticated reading; position and size are plaintext
     * offsets and each read authenticates only the segments it touches.
     *
     * @throws StorageException.ObjectMissing if the file does not exist.
     */
    @WorkerThread
    fun openSeekableChannel(
        kind: ObjectKind,
        name: String,
        cipher: VaultObjectCipher,
    ): SeekableByteChannel {
        val file = layout.objectFile(kind, name)
        val channel =
            try {
                FileChannel.open(file.toPath(), StandardOpenOption.READ)
            } catch (_: NoSuchFileException) {
                throw StorageException.ObjectMissing()
            } catch (_: IOException) {
                throw StorageException.Io()
            }
        return openOrClose(channel) { cipher.newSeekableDecryptingChannel(channel, kind, name) }
    }

    /**
     * Decrypts the whole object and returns its plaintext SHA-256 and size.
     *
     * @throws StorageException.ObjectMissing if the file does not exist.
     * @throws VaultCryptoException if the object is corrupted, truncated or not readable with the keyset.
     */
    suspend fun verify(
        kind: ObjectKind,
        name: String,
        cipher: VaultObjectCipher,
    ): ObjectDigest =
        withContext(dispatcher) {
            val job = currentCoroutineContext()[Job]
            openInputStream(kind, name, cipher).use { plaintext ->
                try {
                    digest(plaintext, job)
                } catch (e: VaultCryptoException) {
                    throw e
                } catch (e: StorageException) {
                    throw e
                } catch (_: IOException) {
                    throw StorageException.Io()
                }
            }
        }

    @WorkerThread
    fun exists(
        kind: ObjectKind,
        name: String,
    ): Boolean = layout.objectFile(kind, name).isFile

    /**
     * Removes an object file with a plain `unlink`: flash storage gives no
     * guarantee of physical overwrite (spec 2.2, risk 7).
     *
     * @return `true` if the object no longer exists.
     */
    @WorkerThread
    fun delete(
        kind: ObjectKind,
        name: String,
    ): Boolean {
        val file = layout.objectFile(kind, name)
        val gone = file.delete() || !file.exists()
        if (gone) syncDirectory(layout.directoryFor(kind))
        return gone
    }

    private fun writeTemporary(
        temporary: File,
        cipher: VaultObjectCipher,
        kind: ObjectKind,
        name: String,
        job: Job?,
        progress: WriteProgress?,
        writer: (OutputStream) -> Unit,
    ): ObjectDigest {
        val file =
            try {
                FileOutputStream(temporary)
            } catch (e: IOException) {
                throw storageFailure(e)
            }
        val guarded = GuardedOutputStream(outputDecorator(file))
        val digest = MessageDigest.getInstance(SHA_256)
        try {
            val sink = PlaintextSink(cipher.newEncryptingStream(guarded, kind, name), digest, job, progress)
            writer(sink)
            // Writes the final segment; an unclosed object never authenticates.
            sink.close()
            try {
                file.fd.sync()
                file.close()
            } catch (e: IOException) {
                throw storageFailure(e)
            }
            return ObjectDigest(sink.size, digest.digest())
        } catch (e: Throwable) {
            try {
                file.close()
            } catch (_: IOException) {
                // The temporary is deleted next; the original failure is what matters.
            }
            // The encryptor may wrap a failure of the file; report the file's own error.
            guarded.failure?.let { throw it }
            throw e
        }
    }

    private fun validate(
        temporary: File,
        cipher: VaultObjectCipher,
        kind: ObjectKind,
        name: String,
        written: ObjectDigest,
        job: Job?,
        progress: WriteProgress?,
    ) {
        val read =
            try {
                FileInputStream(temporary).use { input ->
                    cipher.newDecryptingStream(input, kind, name).use { digest(it, job, progress) }
                }
            } catch (_: VaultCryptoException) {
                throw StorageException.ValidationFailed()
            } catch (_: IOException) {
                throw StorageException.Io()
            }
        if (read.size != written.size || !MessageDigest.isEqual(read.sha256, written.sha256)) {
            throw StorageException.ValidationFailed()
        }
    }

    private fun digest(
        plaintext: InputStream,
        job: Job?,
        progress: WriteProgress? = null,
    ): ObjectDigest {
        val digest = MessageDigest.getInstance(SHA_256)
        val buffer = ByteArray(BUFFER_SIZE)
        var size = 0L
        try {
            while (true) {
                job?.ensureActive()
                val count = plaintext.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
                size += count
                progress?.onProgress(WritePhase.VALIDATING, size)
            }
        } finally {
            buffer.fill(0)
        }
        return ObjectDigest(size, digest.digest())
    }

    private fun storageFailure(error: IOException): StorageException =
        if (errors.isOutOfSpace(error)) StorageException.StorageFull() else StorageException.Io()

    private fun <C : AutoCloseable, T> openOrClose(
        resource: C,
        open: () -> T,
    ): T =
        try {
            open()
        } catch (e: Throwable) {
            resource.close()
            when (e) {
                is VaultCryptoException, is StorageException -> throw e
                is IOException -> throw StorageException.Io()
                else -> throw e
            }
        }

    /**
     * Wraps the file stream: translates its I/O errors into [StorageException]
     * (ENOSPC → [StorageException.StorageFull]) and remembers them, since
     * the encryptor may rethrow them wrapped. Closing only flushes; the file
     * itself is synced and closed by [writeTemporary].
     */
    private inner class GuardedOutputStream(
        private val delegate: OutputStream,
    ) : OutputStream() {
        var failure: StorageException? = null
            private set

        override fun write(b: Int) = guard { delegate.write(b) }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) = guard { delegate.write(b, off, len) }

        override fun flush() = guard { delegate.flush() }

        override fun close() = flush()

        private inline fun guard(block: () -> Unit) {
            failure?.let { throw it }
            try {
                block()
            } catch (e: IOException) {
                val translated = e as? StorageException ?: storageFailure(e)
                failure = translated
                throw translated
            }
        }
    }

    private companion object {
        const val SHA_256 = "SHA-256"
        const val BUFFER_SIZE = 64 * 1024
    }
}

/** Hashes and counts the plaintext on its way to the encryptor; stops when the coroutine is cancelled. */
private class PlaintextSink(
    private val encrypting: OutputStream,
    private val digest: MessageDigest,
    private val job: Job?,
    private val progress: WriteProgress?,
) : OutputStream() {
    var size = 0L
        private set
    private var closed = false

    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) {
        check(!closed) { "Stream closed" }
        job?.ensureActive()
        encrypting.write(b, off, len)
        digest.update(b, off, len)
        size += len
        progress?.onProgress(WritePhase.ENCRYPTING, size)
    }

    override fun flush() = encrypting.flush()

    override fun close() {
        if (closed) return
        closed = true
        encrypting.close()
    }
}

/** Step of [VaultObjectStore.write] that a progress report refers to. */
enum class WritePhase {
    /** Plaintext read from the writer, encrypted into the temporary. */
    ENCRYPTING,

    /** Temporary decrypted back and hashed (D1). */
    VALIDATING,
}

/** Progress of a write: plaintext bytes processed so far in [WritePhase]. Must not block. */
fun interface WriteProgress {
    fun onProgress(
        phase: WritePhase,
        plaintextBytes: Long,
    )
}

/**
 * A name marked active in [ActiveObjectNames] until [close]. Idempotent.
 */
class ObjectReservation internal constructor(
    val kind: ObjectKind,
    val name: String,
    private val activeNames: ActiveObjectNames,
) : AutoCloseable {
    @Volatile
    var isClosed: Boolean = false
        private set

    override fun close() {
        if (isClosed) return
        isClosed = true
        activeNames.release(name)
    }

    override fun toString(): String = "ObjectReservation(kind=$kind)"
}

/** Plaintext size and SHA-256 of an object. */
class ObjectDigest(
    val size: Long,
    sha256: ByteArray,
) {
    private val hash = sha256.copyOf()

    val sha256: ByteArray get() = hash.copyOf()

    override fun toString(): String = "ObjectDigest(size=$size)"
}

/** Result of a validated write: the SHA-256 is persisted by the importer (M6). */
class StoredObject(
    val kind: ObjectKind,
    val name: String,
    val plaintextSize: Long,
    sha256: ByteArray,
) {
    private val hash = sha256.copyOf()

    val sha256: ByteArray get() = hash.copyOf()

    override fun toString(): String = "StoredObject(kind=$kind, size=$plaintextSize)"
}
