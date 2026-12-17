package dev.myvault.core.storage

import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.crypto.ContentKeyset
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.database.containsSequence
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * M5 acceptance on the device: objects written and read through the store
 * leave nothing outside `noBackupFilesDir/vault/{objects,thumbs}`, no file
 * of the app holds the plaintext, physical names are random hex, nothing is
 * registered in MediaStore and no temporary survives.
 */
@RunWith(AndroidJUnit4::class)
class ObjectStoragePrivacyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val layout = VaultStorageLayout.default(context)
    private val cipher = VaultObjectCipher(ContentKeyset.generate())
    private val marker = "m5-plaintext-marker-7f3a".toByteArray()

    @Before
    fun setUp() {
        VaultTestRule.reset()
    }

    @After
    fun tearDown() {
        VaultTestRule.reset()
    }

    private fun roots(): List<File> =
        (
            listOfNotNull(context.dataDir, context.externalCacheDir) +
                context.getExternalFilesDirs(null).filterNotNull() +
                context.externalCacheDirs.filterNotNull() +
                context.obbDirs.filterNotNull() +
                @Suppress("DEPRECATION")
                context.externalMediaDirs.filterNotNull()
        ).distinct()

    private fun allFiles(): Map<String, Long> =
        roots()
            .flatMap { root -> root.walkTopDown().filter { it.isFile }.toList() }
            .associate { it.canonicalPath to it.lastModified() }

    /** Plaintext of [size] bytes with [marker] repeated, generated on the fly. */
    private fun markedSource(size: Long): InputStream =
        object : InputStream() {
            var position = 0L

            override fun read(): Int = if (position >= size) -1 else marker[(position++ % marker.size).toInt()].toInt()

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int {
                if (position >= size) return -1
                val count = minOf(len.toLong(), size - position).toInt()
                for (i in 0 until count) b[off + i] = marker[((position + i) % marker.size).toInt()]
                position += count
                return count
            }
        }

    @Test
    fun objectsStayInThePrivateVaultDirectories() {
        val before = allFiles()
        val store =
            VaultObjectStore(
                layout,
                SpacePolicy(StorageManagerSpaceProbe(context, layout.root)),
                ErrnoStorageErrorClassifier,
                ActiveObjectNames(),
            )
        val stored =
            runBlocking {
                listOf(
                    ObjectKind.CONTENT to 5L * 1024 * 1024 + 3,
                    ObjectKind.THUMBNAIL to 40L * 1024,
                ).map { (kind, size) ->
                    store.reserve(kind).use { store.write(it, cipher, size, markedSource(size)) }
                }
            }
        stored.forEach { item ->
            store.openInputStream(item.kind, item.name, cipher).use { input ->
                val head = ByteArray(marker.size)
                check(input.read(head) == head.size)
                assertTrue(head.contentEquals(marker))
            }
            store.openSeekableChannel(item.kind, item.name, cipher).use { channel ->
                channel.position(item.plaintextSize - 1)
                assertEquals(1, channel.read(ByteBuffer.allocate(1)))
            }
            runBlocking { store.verify(item.kind, item.name, cipher) }
        }

        val vaultObjects =
            stored.map { layout.objectFile(it.kind, it.name).canonicalPath }.toSet()
        val created = allFiles().filterKeys { it !in before }.keys
        assertEquals(vaultObjects, created)
        stored.forEach { assertTrue(VaultStorageLayout.isValidName(it.name)) }
        assertEquals(emptyList<String>(), layout.temporaryDirectory.list()!!.toList())

        val holdingPlaintext =
            allFiles().keys.filter { path ->
                val file = File(path)
                file.canRead() && file.length() < 64L * 1024 * 1024 && file.readBytes().containsSequence(marker)
            }
        assertEquals(emptyList<String>(), holdingPlaintext)

        // Without media permissions a query returns only items this app contributed.
        val contributed =
            context.contentResolver
                .query(
                    MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                    arrayOf(MediaStore.MediaColumns._ID),
                    null,
                    null,
                    null,
                )?.use { it.count } ?: 0
        assertEquals(0, contributed)
        assertFalse(context.externalCacheDir?.walkTopDown()?.any { it.isFile } ?: false)
    }
}
