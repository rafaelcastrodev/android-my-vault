package dev.myvault.data.thumbnail

import android.app.ActivityManager
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.data.media.ImportResult
import dev.myvault.data.media.ImportState
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.data.media.StartResult
import dev.myvault.data.media.thumbnail
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.ThumbnailRef
import dev.myvault.domain.model.thumbnail
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * ADR 0013 on the device with the app's real container: the image loader
 * over the SQLCipher database, the object store and the Keystore-backed
 * session. Sources are imported through `file:` URIs (ADR 0011).
 */
@RunWith(AndroidJUnit4::class)
class VaultImageLoaderTest {
    @get:Rule
    val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val layout = VaultStorageLayout.default(context)
    private lateinit var sourceDirectory: File

    @Before
    fun setUp() {
        sourceDirectory = File(context.noBackupFilesDir, "test-thumbnails-${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        sourceDirectory.deleteRecursively()
    }

    private val images get() = vault.container.images

    private fun media() = RoomMediaRepository(checkNotNull(vault.container.session.databaseOrNull()).database)

    private fun import(file: File): ThumbnailRef {
        val importer = vault.container.importer
        val token = checkNotNull(importer.selectionToken())
        assertEquals(StartResult.STARTED, importer.start(Uri.fromFile(file).toString(), token))
        val finished =
            runBlocking {
                withTimeout(120_000) { importer.state.first { it is ImportState.Finished } as ImportState.Finished }
            }
        importer.dismissResult()
        return checkNotNull((finished.result as ImportResult.Imported).thumbnail)
    }

    private fun importJpeg(seed: Int): ThumbnailRef =
        import(File(sourceDirectory, "photo-$seed").apply { MediaFixtures.writeJpeg(this, 1600, 1200, seed) })

    private fun item(id: String): MediaItem = runBlocking { checkNotNull(media().get(id)) }

    private fun execute(data: Any): ImageResult =
        runBlocking {
            images.imageLoader.execute(
                ImageRequest
                    .Builder(context)
                    .data(data)
                    .size(256)
                    .build(),
            )
        }

    /** Every file under [directory], with its size, to see anything new or grown. */
    private fun snapshot(directory: File): Map<String, Long> =
        directory
            .walkTopDown()
            .filter { it.isFile }
            .associate { it.relativeTo(directory).path to it.length() }

    @Test
    fun loadsThumbnailsWithoutDiskCacheFiles() {
        val refs = (1..3).map { importJpeg(it) }
        val cacheBefore = snapshot(context.cacheDir)
        val codeCacheBefore = snapshot(context.codeCacheDir)

        refs.forEach { ref ->
            val result = execute(ref)
            assertTrue("loaded: $result", result is SuccessResult)
            val image = (result as SuccessResult).image
            assertTrue(image.width in 1..256 || image.height in 1..256)
        }

        assertNull(images.imageLoader.diskCache)
        assertEquals("cacheDir unchanged", cacheBefore, snapshot(context.cacheDir))
        assertEquals("codeCacheDir unchanged", codeCacheBefore, snapshot(context.codeCacheDir))
        assertTrue("decoded images are accounted for, hardware ones too", images.memoryCacheSize > 0)
    }

    @Test
    fun memoryCacheFollowsThePolicy() {
        val memoryClass = context.getSystemService(ActivityManager::class.java).memoryClass
        val expected = VaultImageLoader.memoryCacheBytes(memoryClass)
        assertEquals(expected, images.memoryCacheBytes)
        assertEquals(expected, checkNotNull(images.imageLoader.memoryCache).maxSize)
        assertTrue(expected <= VaultImageLoader.MEMORY_CACHE_CAP_BYTES)
    }

    @Test
    fun lockClearsTheCacheAndRefusesRequests() {
        val ref = importJpeg(4)
        assertTrue(execute(ref) is SuccessResult)
        assertTrue(images.memoryCacheSize > 0)

        vault.container.vaultAccess.lock()

        runBlocking { withTimeout(5_000) { while (images.memoryCacheSize > 0) kotlinx.coroutines.delay(10) } }
        val refused = execute(ref)
        assertTrue(refused is ErrorResult)
        assertTrue((refused as ErrorResult).throwable is ThumbnailUnavailableException.Locked)
    }

    @Test
    fun onlyThumbnailReferencesAreAccepted() {
        val file = File(sourceDirectory, "plain.jpg").apply { MediaFixtures.writeJpeg(this, 64, 64, seed = 5) }
        assertTrue(execute(file) is ErrorResult)
        assertTrue(execute(Uri.fromFile(file)) is ErrorResult)
    }

    @Test
    fun missingThumbnailIsRegeneratedFromTheEncryptedContent() {
        val ref = importJpeg(6)
        val old = checkNotNull(ref.thumbnailName)
        assertTrue(layout.objectFile(ObjectKind.THUMBNAIL, old).delete())

        assertTrue(execute(ref) is SuccessResult)

        val replaced = checkNotNull(item(ref.itemId).thumbnailName)
        assertNotEquals(old, replaced)
        assertTrue(layout.objectFile(ObjectKind.THUMBNAIL, replaced).isFile)
        assertEquals(listOf(replaced), layout.thumbnailsDirectory.list()!!.toList())
    }

    @Test
    fun corruptedThumbnailIsRegeneratedAndTheOldFileDeleted() {
        val ref = importJpeg(7)
        val old = checkNotNull(ref.thumbnailName)
        val file = layout.objectFile(ObjectKind.THUMBNAIL, old)
        val bytes = file.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0x40).toByte()
        file.writeBytes(bytes)

        assertTrue(execute(ref) is SuccessResult)

        val replaced = checkNotNull(item(ref.itemId).thumbnailName)
        assertNotEquals(old, replaced)
        assertFalse("old file deleted", file.exists())
        // The stale reference keeps working: the row already points at the new thumbnail.
        images.clearMemory()
        assertTrue(execute(ref) is SuccessResult)
        assertTrue(execute(item(ref.itemId).thumbnail) is SuccessResult)
    }

    @Test
    fun videoThumbnailIsRegeneratedFromTheEncryptedContent() {
        val ref = import(File(sourceDirectory, "clip").apply { MediaFixtures.writeMp4(this) })
        val old = checkNotNull(ref.thumbnailName)
        assertTrue(layout.objectFile(ObjectKind.THUMBNAIL, old).delete())

        assertTrue(execute(ref) is SuccessResult)
        assertNotEquals(old, item(ref.itemId).thumbnailName)
    }
}
