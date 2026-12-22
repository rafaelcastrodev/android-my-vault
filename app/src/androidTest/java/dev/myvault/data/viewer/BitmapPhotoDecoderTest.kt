package dev.myvault.data.viewer

import android.graphics.Bitmap
import android.media.ExifInterface
import android.os.Looper
import android.os.storage.StorageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.crypto.ContentKeyset
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.storage.ActiveObjectNames
import dev.myvault.core.storage.ErrnoStorageErrorClassifier
import dev.myvault.core.storage.SpacePolicy
import dev.myvault.core.storage.StorageManagerSpaceProbe
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.testing.MediaFixtures
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BitmapPhotoDecoderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.noBackupFilesDir, "test-viewer-${UUID.randomUUID()}").apply { mkdirs() }
    private val layout = VaultStorageLayout(File(root, "vault"))
    private val store =
        VaultObjectStore(
            layout,
            SpacePolicy(StorageManagerSpaceProbe(context, root)),
            ErrnoStorageErrorClassifier,
            ActiveObjectNames(),
        )
    private val cipher = VaultObjectCipher(ContentKeyset.generate())
    private val budget = PhotoBudget(384)
    private val decoder = BitmapPhotoDecoder(context.getSystemService(StorageManager::class.java), budget)

    @After fun tearDown() {
        root.deleteRecursively()
    }

    private fun decode(
        file: File,
        allowed: () -> Boolean = { true },
    ): Bitmap {
        assertFalse(Looper.myLooper() == Looper.getMainLooper())
        val name =
            runBlocking {
                store.reserve(ObjectKind.CONTENT).use { reservation ->
                    file.inputStream().use { store.write(reservation, cipher, file.length(), it) }.name
                }
            }
        return store.openSeekableChannel(ObjectKind.CONTENT, name, cipher).use { channel ->
            decoder.decode(channel, allowed)
        }
    }

    @Test fun largeJpegIsBoundedWithoutPlaintextCacheOrLeakedProxyThreads() {
        val source = File(root, "source").apply { MediaFixtures.writeJpeg(this, 5000, 3000, 17) }
        val before = cacheFiles()
        repeat(3) {
            val bitmap = decode(source)
            assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)
            assertTrue(bitmap.width <= 4096 && bitmap.height <= 4096)
            assertTrue(bitmap.allocationByteCount <= budget.bytes)
            bitmap.recycle()
        }
        assertEquals(before, cacheFiles())
        assertTrue(layout.temporaryDirectory.list().isNullOrEmpty())
        assertTrue(layout.objectsDirectory.listFiles()!!.all { !it.readBytes().contentEquals(source.readBytes()) })
        val deadline = System.nanoTime() + 3_000_000_000L
        while (proxyThreads() > 0 && System.nanoTime() < deadline) Thread.yield()
        assertEquals(0, proxyThreads())
    }

    @Test fun allExifOrientationsAreAppliedIncludingMirroring() {
        for (orientation in 1..8) {
            val file = File(root, "exif-$orientation")
            val bitmap = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
            for (x in 0 until 80) {
                for (y in 0 until 40) {
                    bitmap.setPixel(
                        x,
                        y,
                        if (x <
                            40
                        ) {
                            android.graphics.Color.RED
                        } else {
                            android.graphics.Color.GREEN
                        },
                    )
                }
            }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            bitmap.recycle()
            ExifInterface(file.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
            val decoded = decode(file)
            assertEquals(if (orientation >= 5) 40 else 80, decoded.width)
            assertEquals(if (orientation >= 5) 80 else 40, decoded.height)
            if (orientation == ExifInterface.ORIENTATION_FLIP_HORIZONTAL) {
                assertTrue(android.graphics.Color.green(decoded.getPixel(5, 5)) > 200)
            }
            decoded.recycle()
        }
    }

    @Test fun platformPngWebpAndAnimatedGifDecodeAsStaticSoftwareBitmaps() {
        for (format in listOf(Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.WEBP_LOSSLESS)) {
            val source = File(root, format.name)
            val original = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
            original.eraseColor(android.graphics.Color.BLUE)
            source.outputStream().use { original.compress(format, 100, it) }
            original.recycle()
            val bitmap = decode(source)
            assertEquals(120, bitmap.width)
            assertEquals(80, bitmap.height)
            assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)
            bitmap.recycle()
        }
        val gif =
            File(root, "gif").apply {
                val singleFrame =
                    android.util.Base64.decode(
                        "R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7",
                        android.util.Base64.DEFAULT,
                    )
                // Keep the global palette, repeat the frame, and terminate the two-frame GIF.
                val headerAndFrame = singleFrame.copyOfRange(0, singleFrame.lastIndex)
                val secondFrame = singleFrame.copyOfRange(19, singleFrame.lastIndex)
                writeBytes(headerAndFrame + secondFrame + byteArrayOf(0x3b))
            }
        decode(gif).also {
            assertEquals(1, it.width)
            it.recycle()
        }
    }

    @Test fun undecodableAndCancelledReadsFailWithoutProxyLeaks() {
        val junk = File(root, "junk").apply { writeBytes(ByteArray(200_000) { it.toByte() }) }
        assertTrue(runCatching { decode(junk) }.isFailure)
        val jpeg = File(root, "jpeg").apply { MediaFixtures.writeJpeg(this, 1600, 1200, 4) }
        assertTrue(runCatching { decode(jpeg) { false } }.isFailure)
    }

    private fun cacheFiles(): Map<String, Long> =
        listOf(context.cacheDir, context.codeCacheDir)
            .flatMap { root ->
                root
                    .walkTopDown()
                    .filter { it.isFile }
                    .map { it.absolutePath to it.length() }
                    .toList()
            }.toMap()

    private fun proxyThreads(): Int =
        Thread.getAllStackTraces().keys.count {
            it.isAlive &&
                it.name == "vault-image-proxy"
        }
}
