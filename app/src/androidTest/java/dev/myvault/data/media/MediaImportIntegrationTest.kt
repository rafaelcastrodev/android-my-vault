package dev.myvault.data.media

import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.database.VaultDatabase
import dev.myvault.core.database.containsSequence
import dev.myvault.core.database.queryLong
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** `file:` sources are not MediaStore items: the deletion is never offered (ADR 0012, D1). */
private val NOT_DELETABLE = OriginalState.Settled(OriginalOutcome.UNSUPPORTED)

/**
 * M6 end to end on the device with the app's real container: the importer
 * with [ContentMediaSource], [AndroidThumbnailGenerator], the object store
 * and the SQLCipher database of the unlocked vault. Sources are generated in
 * an app-private directory and imported through `file:` URIs (the Photo
 * Picker itself needs a person; see the manual test in ADR 0011).
 */
@RunWith(AndroidJUnit4::class)
class MediaImportIntegrationTest {
    @get:Rule
    val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val layout = VaultStorageLayout.default(context)
    private lateinit var sourceDirectory: File

    @Before
    fun setUp() {
        sourceDirectory = File(context.noBackupFilesDir, "test-import-${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        sourceDirectory.deleteRecursively()
    }

    private val importer get() = vault.container.importer

    private val database: VaultDatabase get() = checkNotNull(vault.container.session.databaseOrNull()).database

    private val cipher: VaultObjectCipher get() = checkNotNull(vault.container.session.withKeys { it.objectCipher })

    private fun import(file: File): ImportResult {
        val token = checkNotNull(importer.selectionToken())
        assertEquals(StartResult.STARTED, importer.start(Uri.fromFile(file).toString(), token))
        val finished =
            runBlocking {
                withTimeout(120_000) { importer.state.first { it is ImportState.Finished } as ImportState.Finished }
            }
        importer.dismissResult()
        return finished.result
    }

    private fun itemFor(file: File): MediaItem =
        runBlocking { checkNotNull(RoomMediaRepository(database).findByContentSha256(MediaFixtures.sha256(file))) }

    private fun decryptThumbnail(name: String) =
        vault.container.objectStore
            .openInputStream(ObjectKind.THUMBNAIL, name, cipher)
            .use { it.readBytes() }

    private fun assertOperationClosed(item: MediaItem) {
        runBlocking {
            assertEquals(
                1L,
                database.queryLong(
                    "SELECT COUNT(*) FROM import_operations WHERE mediaItemId = '${item.id}' " +
                        "AND status = 'ORIGINAL_REMAINS' AND errorCode = 'DELETE_UNSUPPORTED' AND sourceUri IS NULL",
                ),
            )
            assertEquals(
                0L,
                database.queryLong("SELECT COUNT(*) FROM import_operations WHERE sourceUri IS NOT NULL"),
            )
        }
    }

    private fun assertContentMatches(
        item: MediaItem,
        source: File,
    ) {
        val digest = runBlocking { vault.container.objectStore.verify(ObjectKind.CONTENT, item.objectName, cipher) }
        assertEquals(source.length(), digest.size)
        assertArrayEquals(MediaFixtures.sha256(source), digest.sha256)
        assertEquals(source.length(), item.fileSize)
    }

    @Test
    fun importsAnImageWithItsThumbnail() {
        val source = File(sourceDirectory, "photo").apply { MediaFixtures.writeJpeg(this, 1600, 1200, seed = 1) }
        val sourceDigest = MediaFixtures.sha256(source)

        val result = import(source)

        val item = itemFor(source)
        assertEquals(ImportResult.Imported(MediaKind.IMAGE, item.thumbnailName, NOT_DELETABLE), result)
        assertEquals("image/jpeg", item.mimeType)
        assertContentMatches(item, source)
        val thumbnailName = checkNotNull(item.thumbnailName)
        val thumbnail = decryptThumbnail(thumbnailName)
        assertEquals("WEBP", String(thumbnail, 8, 4, Charsets.US_ASCII))
        val decoded = checkNotNull(BitmapFactory.decodeByteArray(thumbnail, 0, thumbnail.size))
        assertEquals(512, decoded.width)
        assertEquals(384, decoded.height)
        assertOperationClosed(item)
        assertArrayEquals("the original is untouched", sourceDigest, MediaFixtures.sha256(source))
        assertArrayEquals(thumbnail, runBlocking { importer.readThumbnail(thumbnailName) })
    }

    @Test
    fun importsAVideoGeneratedWithMediaCodec() {
        val source = File(sourceDirectory, "clip").apply { MediaFixtures.writeMp4(this) }

        val result = import(source)

        val item = itemFor(source)
        assertEquals(ImportResult.Imported(MediaKind.VIDEO, item.thumbnailName, NOT_DELETABLE), result)
        assertEquals("video/mp4", item.mimeType)
        assertEquals(MediaKind.VIDEO, item.kind)
        assertContentMatches(item, source)
        val thumbnail = decryptThumbnail(checkNotNull(item.thumbnailName))
        val decoded = checkNotNull(BitmapFactory.decodeByteArray(thumbnail, 0, thumbnail.size))
        assertTrue(decoded.width in 1..512 && decoded.height in 1..512)
        assertEquals(4f / 3f, decoded.width.toFloat() / decoded.height, 0.05f)
        assertOperationClosed(item)
    }

    @Test
    fun importingTheSameContentTwiceKeepsOneItem() {
        val source = File(sourceDirectory, "photo").apply { MediaFixtures.writeJpeg(this, 640, 480, seed = 2) }
        val copy = File(sourceDirectory, "copy").apply { writeBytes(source.readBytes()) }
        val first = import(source) as ImportResult.Imported
        val objectsAfterFirst = layout.objectsDirectory.list()!!.toSet()

        assertEquals(ImportResult.AlreadyInVault(MediaKind.IMAGE, first.thumbnailName, NOT_DELETABLE), import(copy))
        assertEquals(objectsAfterFirst, layout.objectsDirectory.list()!!.toSet())
        runBlocking {
            assertEquals(1L, database.queryLong("SELECT COUNT(*) FROM media_items"))
            assertEquals(
                2L,
                database.queryLong("SELECT COUNT(*) FROM import_operations WHERE status = 'ORIGINAL_REMAINS'"),
            )
        }
    }

    @Test
    fun unsupportedFileLeavesNothing() {
        val pdf = "%PDF-1.7\n".toByteArray() + ByteArray(4096) { it.toByte() }
        val source = File(sourceDirectory, "doc").apply { writeBytes(pdf) }
        val objectsBefore =
            layout.objectsDirectory
                .list()
                ?.toSet()
                .orEmpty()
        assertEquals(ImportResult.Failed(ImportFailure.UNSUPPORTED_TYPE), import(source))
        assertEquals(
            objectsBefore,
            layout.objectsDirectory
                .list()
                ?.toSet()
                .orEmpty(),
        )
        runBlocking {
            assertEquals(0L, database.queryLong("SELECT COUNT(*) FROM media_items"))
            assertEquals(
                1L,
                database.queryLong(
                    "SELECT COUNT(*) FROM import_operations WHERE status = 'FAILED' " +
                        "AND errorCode = 'UNSUPPORTED_TYPE' AND sourceUri IS NULL",
                ),
            )
        }
    }

    /**
     * Privacy (spec 2.1, 2.5): after importing a photo and a video, the only new
     * files of the app are the objects and thumbnails in the private vault
     * (plus the database journal), no file outside the sources holds any
     * stretch of their plaintext, nothing is in MediaStore and `tmp/` is empty.
     */
    @Test
    fun importLeavesNoPlaintextOutsideTheVault() {
        val photo = File(sourceDirectory, "photo").apply { MediaFixtures.writeJpeg(this, 1200, 900, seed = 3) }
        val clip = File(sourceDirectory, "clip").apply { MediaFixtures.writeMp4(this) }
        val before = allFiles()

        assertTrue(import(photo) is ImportResult.Imported)
        assertTrue(import(clip) is ImportResult.Imported)

        val items = listOf(itemFor(photo), itemFor(clip))
        val expected =
            items
                .flatMap { item ->
                    listOfNotNull(
                        layout.objectFile(ObjectKind.CONTENT, item.objectName),
                        item.thumbnailName?.let { layout.objectFile(ObjectKind.THUMBNAIL, it) },
                    )
                }.map { it.canonicalPath }
                .toSet()
        val journal = File(layout.root, "vault.db-journal").canonicalPath
        val created = allFiles().keys - before.keys - journal
        assertEquals(expected, created)
        assertEquals(emptyList<String>(), layout.temporaryDirectory.list()!!.toList())

        val needles =
            listOf(photo, clip).flatMap { source ->
                val bytes = source.readBytes()
                listOf(bytes.size / 4, bytes.size / 2, bytes.size * 3 / 4, bytes.size - 64)
                    .map { bytes.copyOfRange(it, it + 32) }
            }
        val holdingPlaintext =
            allFiles().keys.filter { path ->
                val file = File(path)
                file.canRead() && file.length() < 64L * 1024 * 1024 &&
                    file.readBytes().let { content -> needles.any { content.containsSequence(it) } }
            }
        assertEquals(emptyList<String>(), holdingPlaintext)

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

    /** Every file of the app except the generated sources, with its modification time. */
    private fun allFiles(): Map<String, Long> {
        val sources = sourceDirectory.canonicalPath
        return (
            listOfNotNull(context.dataDir, context.externalCacheDir) +
                context.getExternalFilesDirs(null).filterNotNull() +
                context.externalCacheDirs.filterNotNull() +
                context.obbDirs.filterNotNull()
        ).distinct()
            .flatMap { root -> root.walkTopDown().filter { it.isFile }.toList() }
            .filterNot { it.canonicalPath.startsWith(sources) }
            .associate { it.canonicalPath to it.lastModified() }
    }
}
