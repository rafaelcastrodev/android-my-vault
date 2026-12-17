package dev.myvault.core.storage

import android.system.ErrnoException
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.crypto.ContentKeyset
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultObjectCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * M5 on the device: the real `StorageManager` probe, the errno classifier
 * with a constructed `ErrnoException`, directory `fsync` on the app's file
 * system and the full write path with the real space policy.
 */
@RunWith(AndroidJUnit4::class)
class StoragePlatformTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.noBackupFilesDir, "test-storage-${UUID.randomUUID()}")
    private val layout = VaultStorageLayout(root)
    private val cipher = VaultObjectCipher(ContentKeyset.generate())

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun enospc() = IOException("write failed", ErrnoException("write", OsConstants.ENOSPC))

    private fun store(decorator: (OutputStream) -> OutputStream = { it }) =
        VaultObjectStore(
            layout = layout,
            spacePolicy = SpacePolicy(StorageManagerSpaceProbe(context, root)),
            errors = ErrnoStorageErrorClassifier,
            activeNames = ActiveObjectNames(),
            names = ObjectNameGenerator(),
            dispatcher = Dispatchers.IO,
            syncDirectory = { FileSync.syncDirectory(it) },
            outputDecorator = decorator,
        )

    @Test
    fun storageManagerProbeReportsTheDataVolume() {
        val probe = StorageManagerSpaceProbe(context, root)
        assertTrue(probe.freeBytes() > 0)
        assertTrue(probe.allocatableBytes() > 0)
        // Nothing to clear when the space is already free.
        probe.allocate(1024)
        SpacePolicy(probe).ensureSpace(1024L * 1024)
        assertEquals(
            StorageException.StorageFull::class.java,
            runCatching { SpacePolicy(probe).ensureSpace(1L shl 50) }.exceptionOrNull()?.javaClass,
        )
    }

    @Test
    fun errnoClassifierRecognisesOnlyOutOfSpace() {
        assertTrue(ErrnoStorageErrorClassifier.isOutOfSpace(enospc()))
        assertTrue(
            ErrnoStorageErrorClassifier.isOutOfSpace(
                IOException("write failed", ErrnoException("write", OsConstants.EDQUOT)),
            ),
        )
        assertTrue(ErrnoStorageErrorClassifier.isOutOfSpace(IOException(IOException(enospc()))))
        assertFalse(
            ErrnoStorageErrorClassifier.isOutOfSpace(
                IOException("read failed", ErrnoException("read", OsConstants.EIO)),
            ),
        )
        assertFalse(ErrnoStorageErrorClassifier.isOutOfSpace(IOException("No space left on device")))
    }

    @Test
    fun enospcDuringWriteIsStorageFullAndDeletesTemporary() {
        val store =
            store { file ->
                object : FilterOutputStream(file) {
                    var written = 0

                    override fun write(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ) {
                        if (written > 256 * 1024) throw enospc()
                        written += len
                        out.write(b, off, len)
                    }
                }
            }
        val failure =
            runCatching {
                runBlocking {
                    store.reserve(ObjectKind.CONTENT).use {
                        store.write(it, cipher, null) { out -> repeat(16) { out.write(ByteArray(64 * 1024)) } }
                    }
                }
            }.exceptionOrNull()
        assertTrue("got $failure", failure is StorageException.StorageFull)
        assertEquals(
            emptyList<String>(),
            root
                .walkTopDown()
                .filter { it.isFile }
                .map { it.name }
                .toList(),
        )
    }

    @Test
    fun directorySyncWorksOnTheAppFileSystem() {
        layout.ensureDirectories()
        assertTrue(FileSync.syncDirectory(layout.objectsDirectory))
    }

    @Test
    fun writeReadAndVerifyOnDevice() {
        val store = store()
        val plaintext = ByteArray(3 * 1024 * 1024 + 17) { (it * 31).toByte() }
        val stored =
            runBlocking {
                store
                    .reserve(
                        ObjectKind.CONTENT,
                    ).use { store.write(it, cipher, plaintext.size.toLong(), plaintext.inputStream()) }
            }
        val expected = MessageDigest.getInstance("SHA-256").digest(plaintext)
        assertArrayEquals(expected, stored.sha256)
        assertArrayEquals(
            plaintext,
            store.openInputStream(ObjectKind.CONTENT, stored.name, cipher).use { it.readBytes() },
        )
        assertArrayEquals(expected, runBlocking { store.verify(ObjectKind.CONTENT, stored.name, cipher) }.sha256)
        assertEquals(listOf(stored.name), layout.objectsDirectory.list()!!.toList())
        assertEquals(emptyList<String>(), layout.temporaryDirectory.list()!!.toList())
    }
}
