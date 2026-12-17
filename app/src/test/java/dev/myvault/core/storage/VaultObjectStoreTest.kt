package dev.myvault.core.storage

import dev.myvault.core.crypto.ContentKeyset
import dev.myvault.core.crypto.GeneratedInputStream
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.TEST_SEGMENT_SIZE
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.crypto.assertThrowsType
import dev.myvault.core.crypto.byteAt
import dev.myvault.core.crypto.content
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VaultObjectStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var layout: VaultStorageLayout
    private val probe = FakeSpaceProbe()
    private val active = ActiveObjectNames()
    private val cipher = VaultObjectCipher(ContentKeyset.generate(TEST_SEGMENT_SIZE))
    private val synced = mutableListOf<String>()

    @Before
    fun setUp() {
        layout = VaultStorageLayout(folder.newFolder("vault"))
    }

    private fun store(decorator: (OutputStream) -> OutputStream = { it }) =
        VaultObjectStore(
            layout = layout,
            spacePolicy = SpacePolicy(probe),
            errors = FakeClassifier,
            activeNames = active,
            names = ObjectNameGenerator(),
            dispatcher = Dispatchers.IO,
            syncDirectory = { synced += it.name },
            outputDecorator = decorator,
        )

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun writeBytes(
        store: VaultObjectStore,
        bytes: ByteArray,
        kind: ObjectKind = ObjectKind.CONTENT,
        declaredSize: Long? = bytes.size.toLong(),
    ): StoredObject =
        runBlocking {
            store.reserve(kind).use { reservation ->
                store.write(reservation, cipher, declaredSize) { out -> out.write(bytes) }
            }
        }

    private fun vaultFiles() = layout.root.relativeFiles()

    /** Fails with [failure] once [after] bytes reached the file. */
    private fun failingAfter(
        after: Int,
        failure: () -> IOException,
    ): (OutputStream) -> OutputStream =
        { file ->
            object : FilterOutputStream(file) {
                var written = 0

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) {
                    if (written + len > after) throw failure()
                    written += len
                    out.write(b, off, len)
                }

                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            }
        }

    @Test
    fun writeReportsEncryptionThenValidationProgress() {
        val store = store()
        val plaintext = content(3 * TEST_SEGMENT_SIZE + 7)
        val reports = mutableListOf<Pair<WritePhase, Long>>()
        runBlocking {
            store.reserve(ObjectKind.CONTENT).use { reservation ->
                store.write(
                    reservation,
                    cipher,
                    plaintext.size.toLong(),
                    { phase, bytes -> reports += phase to bytes },
                ) { out ->
                    plaintext.toList().chunked(1000).forEach { out.write(it.toByteArray()) }
                }
            }
        }
        val encrypting = reports.filter { it.first == WritePhase.ENCRYPTING }.map { it.second }
        val validating = reports.filter { it.first == WritePhase.VALIDATING }.map { it.second }
        assertEquals(reports.indexOfLast { it.first == WritePhase.ENCRYPTING } + 1, encrypting.size)
        assertEquals(encrypting.sorted(), encrypting)
        assertEquals(validating.sorted(), validating)
        assertEquals(plaintext.size.toLong(), encrypting.last())
        assertEquals(plaintext.size.toLong(), validating.last())
    }

    @Test
    fun writeStoresUnderObjectsAndReadsBack() {
        val store = store()
        val plaintext = content(5 * TEST_SEGMENT_SIZE + 123)
        val stored = writeBytes(store, plaintext)

        assertEquals(plaintext.size.toLong(), stored.plaintextSize)
        assertArrayEquals(sha256(plaintext), stored.sha256)
        assertTrue(VaultStorageLayout.isValidName(stored.name))
        assertEquals(listOf("objects/${stored.name}"), vaultFiles())
        assertTrue(store.exists(ObjectKind.CONTENT, stored.name))
        assertTrue(VaultStorageLayout.OBJECTS in synced)

        val read = store.openInputStream(ObjectKind.CONTENT, stored.name, cipher).use { it.readBytes() }
        assertArrayEquals(plaintext, read)

        store.openSeekableChannel(ObjectKind.CONTENT, stored.name, cipher).use { channel ->
            assertEquals(plaintext.size.toLong(), channel.size())
            val buffer = ByteBuffer.allocate(300)
            channel.position(3L * TEST_SEGMENT_SIZE - 100)
            while (buffer.hasRemaining()) check(channel.read(buffer) > 0)
            assertArrayEquals(
                plaintext.copyOfRange(3 * TEST_SEGMENT_SIZE - 100, 3 * TEST_SEGMENT_SIZE + 200),
                buffer.array(),
            )
        }

        val digest = runBlocking { store.verify(ObjectKind.CONTENT, stored.name, cipher) }
        assertEquals(plaintext.size.toLong(), digest.size)
        assertArrayEquals(sha256(plaintext), digest.sha256)
    }

    @Test
    fun storedBytesDoNotContainThePlaintext() {
        val store = store()
        val marker = "vault-plaintext-marker".toByteArray()
        val stored = writeBytes(store, marker + marker)
        val bytes = layout.objectFile(ObjectKind.CONTENT, stored.name).readBytes()
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("vault-plaintext-marker"))
    }

    @Test
    fun thumbnailsGoToThumbsAndAreBoundToTheirKind() {
        val store = store()
        val stored = writeBytes(store, content(1000), ObjectKind.THUMBNAIL)
        assertEquals(listOf("thumbs/${stored.name}"), vaultFiles())
        assertThrowsType<StorageException.ObjectMissing> {
            store.openInputStream(
                ObjectKind.CONTENT,
                stored.name,
                cipher,
            )
        }
        // Moved to the other directory, the associated data no longer matches.
        layout
            .objectFile(
                ObjectKind.THUMBNAIL,
                stored.name,
            ).renameTo(layout.objectFile(ObjectKind.CONTENT, stored.name))
        assertThrowsType<VaultCryptoException.AuthenticationFailed> {
            store.openInputStream(ObjectKind.CONTENT, stored.name, cipher).use { it.readBytes() }
        }
    }

    @Test
    fun emptyAndStreamedObjects() {
        val store = store()
        val empty = writeBytes(store, ByteArray(0))
        assertEquals(0, empty.plaintextSize)
        assertArrayEquals(sha256(ByteArray(0)), empty.sha256)

        val size = 2L * 1024 * 1024 + 7
        val streamed =
            runBlocking {
                store.reserve(ObjectKind.CONTENT).use { store.write(it, cipher, null, GeneratedInputStream(size)) }
            }
        assertEquals(size, streamed.plaintextSize)
        val digest = MessageDigest.getInstance("SHA-256")
        GeneratedInputStream(size).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        assertArrayEquals(digest.digest(), streamed.sha256)
        store.openInputStream(ObjectKind.CONTENT, streamed.name, cipher).use { input ->
            input.skip(size - 1)
            assertEquals(byteAt(size - 1), input.read().toByte())
            assertEquals(-1, input.read())
        }
    }

    @Test
    fun insufficientSpaceFailsBeforeWriting() {
        probe.free = 0
        probe.allocatable = SpacePolicy.DEFAULT_RESERVE_BYTES
        val store = store()
        var called = false
        val failure =
            runCatching {
                runBlocking {
                    store.reserve(ObjectKind.CONTENT).use {
                        store.write(it, cipher, 1L) { called = true }
                    }
                }
            }.exceptionOrNull()
        assertTrue(failure is StorageException.StorageFull)
        assertFalse(called)
        assertEquals(emptyList<String>(), vaultFiles())
        assertEquals(emptyList<Long>(), probe.allocations)
    }

    @Test
    fun allocatesWhenOnlyOtherAppsCacheMakesRoom() {
        val plaintext = content(10_000)
        val required = cipher.ciphertextSizeUpperBound(plaintext.size.toLong()) + SpacePolicy.DEFAULT_RESERVE_BYTES
        probe.free = required - 1
        probe.allocatable = required
        writeBytes(store(), plaintext)
        assertEquals(listOf(required), probe.allocations)
    }

    @Test
    fun enospcWhileWritingIsStorageFullAndLeavesNothing() {
        val store = store(failingAfter(3 * TEST_SEGMENT_SIZE) { FakeOutOfSpace() })
        val failure = runCatching { writeBytes(store, content(10 * TEST_SEGMENT_SIZE)) }.exceptionOrNull()
        assertTrue("got $failure", failure is StorageException.StorageFull)
        assertEquals(emptyList<String>(), vaultFiles())
    }

    @Test
    fun otherFileErrorIsIoWithoutPath() {
        val store = store(failingAfter(10) { IOException("write failed: EIO ${layout.root}") })
        val failure = runCatching { writeBytes(store, content(5000)) }.exceptionOrNull()
        assertTrue("got $failure", failure is StorageException.Io)
        // Coroutine stack-trace recovery (debug mode in tests) may chain a copy; no link carries the path.
        generateSequence(failure) { it.cause }.forEach { link ->
            assertTrue(link is StorageException.Io)
            assertFalse(link.message.orEmpty().contains(layout.root.path))
        }
        assertEquals(emptyList<String>(), vaultFiles())
    }

    @Test
    fun sourceFailurePropagatesUnchangedAndDeletesTemporary() {
        val store = store()
        val sourceError = IOException("source")
        val failure =
            runCatching {
                runBlocking {
                    store.reserve(ObjectKind.CONTENT).use {
                        store.write(it, cipher, null) { out ->
                            out.write(content(3 * TEST_SEGMENT_SIZE))
                            throw sourceError
                        }
                    }
                }
            }.exceptionOrNull()
        // Stack-trace recovery may hand back a copy with the original as cause.
        assertTrue("got $failure", failure === sourceError || failure?.cause === sourceError)
        assertEquals(emptyList<String>(), vaultFiles())
    }

    @Test
    fun corruptedTemporaryFailsValidationAndLeavesNothing() {
        val store =
            store { file ->
                object : FilterOutputStream(file) {
                    var position = 0L

                    override fun write(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ) {
                        val copy = b.copyOfRange(off, off + len)
                        val target = 200L
                        if (target in position until position + len) {
                            val index = (target - position).toInt()
                            copy[index] = (copy[index].toInt() xor 1).toByte()
                        }
                        position += len
                        out.write(copy)
                    }
                }
            }
        val failure = runCatching { writeBytes(store, content(2 * TEST_SEGMENT_SIZE)) }.exceptionOrNull()
        assertTrue("got $failure", failure is StorageException.ValidationFailed)
        assertEquals(emptyList<String>(), vaultFiles())
    }

    @Test
    fun cancellationDeletesTemporary() =
        runBlocking {
            val store = store()
            val started = CountDownLatch(1)
            val resume = CountDownLatch(1)
            var failure: Throwable? = null
            val job =
                launch(Dispatchers.IO) {
                    try {
                        store.reserve(ObjectKind.CONTENT).use {
                            store.write(it, cipher, null) { out ->
                                out.write(content(2 * TEST_SEGMENT_SIZE))
                                started.countDown()
                                resume.await(5, TimeUnit.SECONDS)
                                out.write(content(TEST_SEGMENT_SIZE))
                            }
                        }
                    } catch (e: Throwable) {
                        failure = e
                        throw e
                    }
                }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertEquals(1, layout.temporaryDirectory.listFiles()!!.size)
            job.cancel()
            resume.countDown()
            job.join()
            assertTrue("got $failure", failure is kotlinx.coroutines.CancellationException)
            assertEquals(emptyList<String>(), vaultFiles())
        }

    @Test
    fun missingObjectIsReported() {
        val store = store()
        val name = ObjectNameGenerator().next()
        assertThrowsType<StorageException.ObjectMissing> { store.openInputStream(ObjectKind.CONTENT, name, cipher) }
        assertThrowsType<StorageException.ObjectMissing> { store.openSeekableChannel(ObjectKind.CONTENT, name, cipher) }
        assertThrowsType<StorageException.ObjectMissing> {
            runBlocking {
                store.verify(
                    ObjectKind.CONTENT,
                    name,
                    cipher,
                )
            }
        }
        assertFalse(store.exists(ObjectKind.CONTENT, name))
    }

    @Test
    fun corruptionIsDetectedOnRead() {
        val store = store()
        val stored = writeBytes(store, content(3 * TEST_SEGMENT_SIZE))
        RandomAccessFile(layout.objectFile(ObjectKind.CONTENT, stored.name), "rw").use { file ->
            val position = 2L * TEST_SEGMENT_SIZE
            file.seek(position)
            val value = file.read()
            file.seek(position)
            file.write(value xor 0x80)
        }
        assertThrowsType<VaultCryptoException.AuthenticationFailed> {
            store.openInputStream(ObjectKind.CONTENT, stored.name, cipher).use { it.readBytes() }
        }
        assertThrowsType<VaultCryptoException.AuthenticationFailed> {
            runBlocking { store.verify(ObjectKind.CONTENT, stored.name, cipher) }
        }
    }

    @Test
    fun truncationIsDetectedOnRead() {
        val store = store()
        val stored = writeBytes(store, content(3 * TEST_SEGMENT_SIZE))
        val file = layout.objectFile(ObjectKind.CONTENT, stored.name)
        RandomAccessFile(file, "rw").use { it.setLength(file.length() - 1) }
        val failure =
            runCatching {
                runBlocking {
                    store.verify(
                        ObjectKind.CONTENT,
                        stored.name,
                        cipher,
                    )
                }
            }.exceptionOrNull()
        assertTrue("got $failure", failure is VaultCryptoException)
    }

    @Test
    fun reservationKeepsTheNameActiveUntilClosed() {
        val store = store()
        val reservation = store.reserve(ObjectKind.CONTENT)
        assertTrue(active.isActive(reservation.name))
        val stored = runBlocking { store.write(reservation, cipher, 3L) { it.write(byteArrayOf(1, 2, 3)) } }
        assertTrue(active.isActive(stored.name))
        reservation.close()
        reservation.close()
        assertFalse(active.isActive(stored.name))
        assertThrowsType<IllegalStateException> { runBlocking { store.write(reservation, cipher, 0L) {} } }
    }

    @Test
    fun existingFileIsNeverReplaced() {
        val store = store()
        val reservation = store.reserve(ObjectKind.CONTENT)
        layout.ensureDirectories()
        val target = layout.objectFile(ObjectKind.CONTENT, reservation.name)
        target.writeBytes(byteArrayOf(7))
        val failure =
            runCatching {
                runBlocking {
                    store.write(
                        reservation,
                        cipher,
                        1L,
                    ) { it.write(1) }
                }
            }.exceptionOrNull()
        assertTrue("got $failure", failure is StorageException.Io)
        assertArrayEquals(byteArrayOf(7), target.readBytes())
        assertEquals(listOf("objects/${reservation.name}"), vaultFiles())
    }

    @Test
    fun deleteRemovesTheObject() {
        val store = store()
        val stored = writeBytes(store, content(100))
        assertTrue(store.delete(ObjectKind.CONTENT, stored.name))
        assertTrue(store.delete(ObjectKind.CONTENT, stored.name))
        assertEquals(emptyList<String>(), vaultFiles())
    }

    @Test
    fun invalidNamesAreRejected() {
        assertThrowsType<IllegalArgumentException> { layout.objectFile(ObjectKind.CONTENT, "../keys/pin.slot") }
        assertThrowsType<IllegalArgumentException> { layout.temporaryFile("ABCDEF0123456789ABCDEF0123456789") }
    }
}
