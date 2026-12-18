package dev.myvault.data.thumbnail

import android.graphics.BitmapFactory
import android.media.ExifInterface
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
import dev.myvault.domain.model.MediaKind
import dev.myvault.testing.MediaFixtures
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * ADR 0013, D7 on the device: thumbnails rebuilt from the encrypted copy,
 * images through [StorageManager.openProxyFileDescriptor] + `ImageDecoder`
 * and videos through `MediaMetadataRetriever` + `MediaDataSource`.
 */
@RunWith(AndroidJUnit4::class)
class EncryptedThumbnailRendererTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.noBackupFilesDir, "test-thumbs-${UUID.randomUUID()}")
    private val sources = File(root, "sources").apply { mkdirs() }
    private val layout = VaultStorageLayout(File(root, "vault"))
    private val cipher = VaultObjectCipher(ContentKeyset.generate())
    private val store =
        VaultObjectStore(
            layout = layout,
            spacePolicy = SpacePolicy(StorageManagerSpaceProbe(context, root)),
            errors = ErrnoStorageErrorClassifier,
            activeNames = ActiveObjectNames(),
        )
    private val renderer = EncryptedThumbnailRenderer(context.getSystemService(StorageManager::class.java))

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun encrypt(file: File): String =
        runBlocking {
            store.reserve(ObjectKind.CONTENT).use { reservation ->
                file.inputStream().use { store.write(reservation, cipher, file.length(), it) }.name
            }
        }

    private fun <T> withPlaintext(
        name: String,
        block: (java.nio.channels.SeekableByteChannel) -> T,
    ): T = store.openSeekableChannel(ObjectKind.CONTENT, name, cipher).use(block)

    @Test
    fun imageThroughProxyDescriptorIsScaledAndRotatedByExif() {
        val jpeg = File(sources, "rotated.jpg")
        MediaFixtures.writeJpeg(jpeg, 1600, 1200, seed = 7)
        ExifInterface(jpeg.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val name = encrypt(jpeg)

        val bitmap = withPlaintext(name) { renderer.decodeImage(it) }
        // 1600×1200 rotated by 90° is portrait; the longest side is 512.
        assertEquals(384, bitmap.width)
        assertEquals(512, bitmap.height)
        bitmap.recycle()

        val webp = withPlaintext(name) { renderer.render(it, MediaKind.IMAGE) }
        val decoded = BitmapFactory.decodeByteArray(checkNotNull(webp), 0, webp.size)
        assertEquals(384, decoded.width)
        assertEquals(512, decoded.height)
    }

    @Test
    fun largeImageStreamsThroughTheDescriptor() {
        val jpeg = File(sources, "large.jpg")
        MediaFixtures.writeJpeg(jpeg, 4000, 3000, seed = 11)
        val name = encrypt(jpeg)

        val bitmap = withPlaintext(name) { renderer.decodeImage(it) }
        assertEquals(512, bitmap.width)
        assertEquals(384, bitmap.height)
    }

    @Test
    fun videoFrameThroughMediaDataSource() {
        val mp4 = File(sources, "clip.mp4")
        MediaFixtures.writeMp4(mp4)
        val name = encrypt(mp4)

        val frame = withPlaintext(name) { renderer.extractFrame(it) }
        assertNotNull(frame)
        assertTrue(frame!!.width in 1..512 && frame.height in 1..512)

        val webp = withPlaintext(name) { renderer.render(it, MediaKind.VIDEO) }
        assertNotNull(webp)
    }

    @Test
    fun undecodablePlaintextYieldsNull() {
        val junk = File(sources, "junk.bin").apply { writeBytes(ByteArray(200_000) { (it * 31).toByte() }) }
        val name = encrypt(junk)

        assertNull(withPlaintext(name) { renderer.render(it, MediaKind.IMAGE) })
        assertNull(withPlaintext(name) { renderer.render(it, MediaKind.VIDEO) })
    }
}
