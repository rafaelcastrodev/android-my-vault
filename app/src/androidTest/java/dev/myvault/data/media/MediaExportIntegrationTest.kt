package dev.myvault.data.media

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.app.AppContainer
import dev.myvault.core.database.VaultDatabaseHandle
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaScope
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.SharedGalleryRule
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.VideoFixtures
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/** Export to the real MediaStore (ADR 0021) from the real vault of the test installation. */
@RunWith(AndroidJUnit4::class)
class MediaExportIntegrationTest {
    private val shared = SharedGalleryRule()
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(shared).around(vault)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var sources: File

    @Before
    fun setUp() {
        sources = File(context.noBackupFilesDir, "test-export-${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        sources.deleteRecursively()
    }

    private val container: AppContainer get() = vault.container

    private fun media() = RoomMediaRepository(checkNotNull(container.session.databaseOrNull()).database)

    private fun source(
        name: String,
        write: (File) -> Unit,
    ) = File(sources, name).also(write)

    /** Imports [file] as the app does and returns its vault item. */
    private fun import(file: File): MediaItem {
        val importer = container.importer
        assertEquals(
            StartResult.STARTED,
            importer.start(Uri.fromFile(file).toString(), checkNotNull(importer.selectionToken())),
        )
        return runBlocking {
            withTimeout(60_000) { importer.state.first { it is ImportState.Finished } }
            importer.dismissResult()
            checkNotNull(media().findByContentSha256(MediaFixtures.sha256(file)))
        }
    }

    private fun MediaExportGateway.export(
        items: List<MediaItem>,
        removeAfter: Boolean = false,
    ): ExportReport {
        assertTrue(start(items.map { it.id }.toSet(), removeAfter, checkNotNull(sessionToken())))
        return runBlocking {
            withTimeout(60_000) { (state.first { it is ExportState.Finished } as ExportState.Finished).report }
        }.also { dismissResult() }
    }

    /** The app's exporter with [gallery] in place of the plain MediaStore port. */
    private fun exporterWith(gallery: SharedGallery): MediaExporter<VaultDatabaseHandle> =
        MediaExporter(
            session = container.session,
            mediaOf = { RoomMediaRepository(it.database) },
            store = container.objectStore,
            gallery = gallery,
            naming = ExportNaming(MimeTypeMap.getSingleton()::getExtensionFromMimeType),
            deleter = container.mediaDeleter,
            scope = container.applicationScope,
        )

    private open class Hooked(
        private val gallery: SharedGallery,
    ) : SharedGallery by gallery

    private fun photo(
        name: String,
        seed: Int,
    ) = source(name) { MediaFixtures.writeJpeg(it, 800, 600, seed) }

    @SuppressLint("ExifInterface")
    private fun addLocation(file: File) {
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "23/1,33/1,1/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "S")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "46/1,38/1,2/1")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2024:03:09 15:04:05")
            saveAttributes()
        }
        assertNotNull(ExifInterface(file.path).latLong())
    }

    @SuppressLint("ExifInterface")
    private fun ExifInterface.latLong(): FloatArray? = FloatArray(2).takeIf { getLatLong(it) }

    @SuppressLint("ExifInterface")
    @Test
    fun photoWithLocationAndVideoComeOutByteForByte() {
        val photo = photo("photo", 21).also(::addLocation)
        val video = source("video") { MediaFixtures.writeMp4(it) }
        val items = listOf(import(photo), import(video))

        val report = container.exporter.export(items)

        assertEquals(
            ExportReport(2, 2, emptyMap(), null, ExportRemoval.NotRequested, items.map { it.id }.toSet()),
            report,
        )
        val (image, clip) = shared.visible().also { assertEquals(2, it.size) }
        assertEquals("image/jpeg", image.mimeType)
        assertEquals("Pictures/Exportados/", image.folder)
        assertTrue(image.name.matches(Regex("""IMG_\d{8}_\d{6}( \(\d+\))?\.jpg""")))
        assertArrayEquals(MediaFixtures.sha256(photo), shared.sha256(image))
        val exif = checkNotNull(context.contentResolver.openInputStream(image.uri)).use { ExifInterface(it) }
        assertNotNull(exif.latLong())
        assertEquals("video/mp4", clip.mimeType)
        assertEquals("Movies/Exportados/", clip.folder)
        assertTrue(clip.name.matches(Regex("""VID_\d{8}_\d{6}( \(\d+\))?\.mp4""")))
        assertArrayEquals(MediaFixtures.sha256(video), shared.sha256(clip))
        assertTrue(shared.pending().isEmpty())
        assertEquals(2, runBlocking { media().count(MediaScope.All) })
    }

    @Test
    fun anItemIsVisibleOnlyAfterItsPublication() {
        val item = import(photo("photo", 22))
        val seen = mutableListOf<Pair<Int, Int>>()
        val gallery =
            object : Hooked(MediaStoreSharedGallery(context)) {
                private fun look() {
                    seen += shared.visible().size to shared.pending().size
                }

                override fun open(copy: SharedCopy) = super.open(copy).also { look() }

                override fun publish(copy: SharedCopy) {
                    look()
                    super.publish(copy)
                    look()
                }
            }
        assertEquals(1, exporterWith(gallery).export(listOf(item)).exported)
        assertEquals(listOf(0 to 1, 0 to 1, 1 to 0), seen)
    }

    @Test
    fun removalLeavesOnlyThePublishedCopy() {
        val photo = photo("photo", 23)
        val item = import(photo)
        val kept = import(photo("kept", 24))
        val file = File(VaultTestRule.vaultDirectory(), "objects/${item.objectName}")
        assertTrue(file.exists())

        val report = container.exporter.export(listOf(item), removeAfter = true)

        assertEquals(ExportRemoval.Done(1, 0, filesPending = false), report.removal)
        assertEquals(setOf(item.id), report.removedIds)
        assertNull(runBlocking { media().get(item.id) })
        assertFalse(file.exists())
        assertNotNull(runBlocking { media().get(kept.id) })
        assertArrayEquals(MediaFixtures.sha256(photo), shared.sha256(shared.visible().single()))
    }

    @Test
    fun aCopyDeletedBeforeTheRemovalKeepsItsItem() {
        val items = listOf(import(photo("a", 25)), import(photo("b", 26)))
        val gallery =
            object : Hooked(MediaStoreSharedGallery(context)) {
                private var checked = 0

                override fun confirm(
                    copy: SharedCopy,
                    size: Long,
                ): Boolean {
                    if (checked++ == 0) assertTrue(delete(copy))
                    return super.confirm(copy, size)
                }
            }
        val report = exporterWith(gallery).export(items, removeAfter = true)
        assertEquals(ExportRemoval.Done(1, unconfirmed = 1, filesPending = false), report.removal)
        assertNotNull(runBlocking { media().get(items[0].id) })
        assertNull(runBlocking { media().get(items[1].id) })
        assertEquals(1, shared.visible().size)
    }

    @Test
    fun aLockInTheMiddleDeletesThePendingItemAndRemovesNothing() {
        val items = listOf(import(photo("a", 27)), import(photo("b", 28)), import(photo("c", 29)))
        val session = container.session
        val gallery =
            object : Hooked(MediaStoreSharedGallery(context)) {
                private var opened = 0

                override fun open(copy: SharedCopy) =
                    super.open(copy).also {
                        if (++opened == 2) {
                            assertEquals(1, shared.pending().size)
                            session.lock()
                        }
                    }
            }
        val report = exporterWith(gallery).export(items, removeAfter = true)

        assertEquals(ExportStop.LOCKED, report.stop)
        assertEquals(1, report.exported)
        assertEquals(ExportRemoval.Interrupted, report.removal)
        assertTrue(report.exportedIds.isEmpty())
        assertTrue(shared.pending().isEmpty())
        assertEquals(1, shared.visible().size)
        items.forEach { assertTrue(File(VaultTestRule.vaultDirectory(), "objects/${it.objectName}").exists()) }
    }

    @Test
    fun aNewProcessDeletesThePendingItemsAndOnlyThem() {
        val item = import(photo("photo", 30))
        assertEquals(1, container.exporter.export(listOf(item)).exported)
        val gallery = MediaStoreSharedGallery(context)
        for (kind in MediaKind.entries) {
            val video = kind == MediaKind.VIDEO
            val left =
                gallery.insertPending(
                    if (video) "VID_left.mp4" else "IMG_left.jpg",
                    if (video) "video/mp4" else "image/jpeg",
                    kind,
                )
            gallery.write(left) { it.write(ByteArray(1024)) }
        }
        assertEquals(2, shared.pending().size)

        // Same files and keys, locked: the cleanup does not wait for an unlock.
        VaultTestRule.restartProcess()

        val deadline = System.nanoTime() + 10_000_000_000
        while (shared.pending().isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(50)
        assertTrue(shared.pending().isEmpty())
        assertEquals(1, shared.visible().size)
    }

    @Test
    fun aCorruptedObjectIsNotPublished() {
        val damaged = import(photo("damaged", 31))
        val good = import(photo("good", 32))
        VideoFixtures.corrupt(File(VaultTestRule.vaultDirectory(), "objects/${damaged.objectName}"), 0.5)

        val report = container.exporter.export(listOf(damaged, good), removeAfter = true)

        assertEquals(mapOf(ExportFailure.UNREADABLE to 1), report.failures)
        assertEquals(setOf(good.id), report.removedIds)
        assertNotNull(runBlocking { media().get(damaged.id) })
        assertEquals(1, shared.rows().size)
    }

    @Test
    fun otherFormatsKeepTheirCollectionExtensionAndBytes() {
        val files =
            linkedMapOf(
                // Header of the format and noise: the bytes are not decodable.
                source("heic") { it.writeBytes(ftyp("heic", "mif1") + noise(40)) } to ("image/heic" to "heic"),
                source("webp") { it.writeWebp() } to ("image/webp" to "webp"),
                source("gif") { it.writeBytes(GIF) } to ("image/gif" to "gif"),
                source("mov") { it.writeMov() } to ("video/quicktime" to "mov"),
                source("mkv") { it.writeBytes(MATROSKA + noise(41)) } to ("video/x-matroska" to "mkv"),
            )
        for ((file, expected) in files) {
            val (mimeType, extension) = expected
            val before = shared.visible().map { it.uri }.toSet()
            val item = import(file)
            assertEquals(mimeType, item.mimeType)

            assertEquals(file.name, 1, container.exporter.export(listOf(item)).exported)

            val row = shared.visible().single { it.uri !in before }
            // The scan at the publication may relabel the container (an MP4 with a QuickTime brand
            // comes back as video/mp4 on the reference device); the collection does not change.
            assertEquals(mimeType.substringBefore('/'), row.mimeType.substringBefore('/'))
            assertEquals(extension, row.name.substringAfterLast('.'))
            assertArrayEquals(file.name, MediaFixtures.sha256(file), shared.sha256(row))
        }
    }

    private fun noise(seed: Int) = kotlin.random.Random(seed).nextBytes(200_000)

    private fun ftyp(vararg brands: String): ByteArray {
        val size = 12 + 4 * brands.size
        return byteArrayOf(0, 0, 0, size.toByte()) + "ftyp".toByteArray() + brands[0].toByteArray() +
            ByteArray(4) + brands.drop(1).fold(ByteArray(0)) { all, brand -> all + brand.toByteArray() }
    }

    private fun File.writeWebp() {
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it)) }
    }

    /** An MP4 whose major brand says QuickTime. */
    private fun File.writeMov() {
        MediaFixtures.writeMp4(this)
        RandomAccessFile(this, "rw").use {
            it.seek(8)
            it.write("qt  ".toByteArray())
        }
    }

    private companion object {
        /** A valid 1×1 GIF. */
        val GIF =
            "GIF89a".toByteArray() +
                byteArrayOf(1, 0, 1, 0, 0x80.toByte(), 0, 0) +
                byteArrayOf(0, 0, 0, -1, -1, -1) +
                byteArrayOf(0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0) +
                byteArrayOf(2, 2, 0x44, 1, 0, 0x3B)

        /** EBML header with DocType "matroska". */
        val MATROSKA =
            byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x8B.toByte(), 0x42, 0x82.toByte(), 0x88.toByte()) +
                "matroska".toByteArray()
    }
}
