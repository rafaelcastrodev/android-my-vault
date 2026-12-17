package dev.myvault.data.media

import dev.myvault.core.crypto.ContentKeyset
import dev.myvault.core.crypto.FailingInputStream
import dev.myvault.core.crypto.GeneratedInputStream
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.TEST_SEGMENT_SIZE
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.crypto.content
import dev.myvault.core.security.UnlockedVaultKeys
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.ActiveObjectNames
import dev.myvault.core.storage.FakeClassifier
import dev.myvault.core.storage.FakeOutOfSpace
import dev.myvault.core.storage.FakeSpaceProbe
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.core.storage.SpacePolicy
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.core.storage.relativeFiles
import dev.myvault.domain.model.ImportStatus
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.SequenceInputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MediaImporterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val data = CatalogData()
    private val source = FakeMediaSource()
    private val probe = FakeSpaceProbe()
    private val activeNames = ActiveObjectNames()
    private val thumbnailCalls = AtomicInteger()
    private var thumbnailer: ThumbnailGenerator = ThumbnailGenerator { _, _ -> THUMBNAIL.copyOf() }
    private var decorator: (OutputStream) -> OutputStream = { it }
    private var keyset = ContentKeyset.generate(TEST_SEGMENT_SIZE)

    private lateinit var layout: VaultStorageLayout
    private lateinit var store: VaultObjectStore
    private lateinit var session: VaultSession<FakeHandle>
    private lateinit var importer: MediaImporter<FakeHandle>

    @Before
    fun setUp() {
        layout = VaultStorageLayout(folder.newFolder("vault"))
        store =
            VaultObjectStore(
                layout = layout,
                spacePolicy = SpacePolicy(probe),
                errors = FakeClassifier,
                activeNames = activeNames,
                names = ObjectNameGenerator(),
                dispatcher = Dispatchers.IO,
                syncDirectory = {},
                outputDecorator = { decorator(it) },
            )
        session = VaultSession(openDatabase = { FakeHandle(data) }, closeScope = scope)
        importer =
            MediaImporter(
                session = session,
                catalogOf = { FakeImportCatalog(it) },
                store = store,
                source = source,
                thumbnails = { uri, kind ->
                    thumbnailCalls.incrementAndGet()
                    thumbnailer.generate(uri, kind)
                },
                scope = scope,
                dispatcher = Dispatchers.IO,
                progressStepBytes = 1,
            )
        unlock()
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun unlock() {
        runBlocking {
            assertEquals(
                VaultSession.OpenResult.OPENED,
                session.open(session.currentGeneration(), UnlockedVaultKeys(keyset, ByteArray(32))),
            )
        }
    }

    private val cipher: VaultObjectCipher get() = VaultObjectCipher(keyset)

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun jpeg(
        size: Int,
        seed: Int = 0,
    ): ByteArray {
        val body = content(size + seed).copyOfRange(seed, seed + size)
        body[0] = 0xFF.toByte()
        body[1] = 0xD8.toByte()
        body[2] = 0xFF.toByte()
        body[3] = 0xE0.toByte()
        return body
    }

    private fun mp4Header(): ByteArray =
        byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + byteArrayOf(0, 0, 2, 0) + "isomavc1".toByteArray()

    private fun addSource(
        uri: String,
        bytes: ByteArray,
        metadata: SourceMetadata = SourceMetadata(sizeBytes = bytes.size.toLong(), mimeType = "image/jpeg"),
    ) {
        source.entries[uri] = FakeMediaSource.Entry(metadata) { ByteArrayInputStream(bytes) }
    }

    private fun startImport(uri: String): StartResult {
        val token = checkNotNull(importer.selectionToken())
        return importer.start(uri, token)
    }

    private fun awaitResult(): ImportResult =
        runBlocking {
            withTimeout(120_000) { importer.state.first { it is ImportState.Finished } as ImportState.Finished }.result
        }

    private fun import(uri: String): ImportResult {
        assertEquals(StartResult.STARTED, startImport(uri))
        return awaitResult()
    }

    private fun awaitRunning(phase: ImportPhase): ImportState.Running =
        runBlocking {
            withTimeout(30_000) {
                importer.state.first { it is ImportState.Running && it.phase == phase } as ImportState.Running
            }
        }

    private fun items(): List<MediaItem> =
        data.media.items.values
            .toList()

    private fun onlyOperation() =
        data.operations.operations.values
            .single()

    private fun vaultFiles(): List<String> = layout.root.relativeFiles()

    private fun assertNoVaultFiles() = assertEquals(emptyList<String>(), vaultFiles())

    private fun decrypt(
        kind: ObjectKind,
        name: String,
    ): ByteArray = store.openInputStream(kind, name, cipher).use { it.readBytes() }

    private fun assertFailed(
        reason: ImportFailure,
        result: ImportResult,
    ) {
        assertEquals(ImportResult.Failed(reason), result)
        val op = onlyOperation()
        assertEquals(ImportStatus.FAILED, op.status)
        assertEquals(reason.code, op.errorCode)
        assertNull(op.sourceUri)
        assertTrue(items().isEmpty())
    }

    // region Success paths

    @Test
    fun importsAnImageEndToEnd() {
        val bytes = jpeg(200_000)
        val taken = Instant.parse("2025-06-01T10:00:00Z")
        addSource(
            "content://picker/1",
            bytes,
            SourceMetadata(bytes.size.toLong(), "image/jpeg", taken, durationMs = 9, width = 4000, height = 3000),
        )

        val result = import("content://picker/1")

        val item = items().single()
        assertEquals(ImportResult.Imported(MediaKind.IMAGE, item.thumbnailName), result)
        assertEquals("image/jpeg", item.mimeType)
        assertEquals(MediaKind.IMAGE, item.kind)
        assertEquals(bytes.size.toLong(), item.fileSize)
        assertEquals(taken, item.originalDate)
        assertNull("duration only for video", item.durationMs)
        assertEquals(4000, item.width)
        assertEquals(3000, item.height)
        assertArrayEquals(sha256(bytes), data.media.hashes.getValue(item.id))
        assertArrayEquals(bytes, decrypt(ObjectKind.CONTENT, item.objectName))
        assertArrayEquals(THUMBNAIL, decrypt(ObjectKind.THUMBNAIL, checkNotNull(item.thumbnailName)))
        assertArrayEquals(THUMBNAIL, runBlocking { importer.readThumbnail(item.thumbnailName) })

        val op = onlyOperation()
        assertEquals(
            listOf(
                ImportStatus.SELECTED,
                ImportStatus.COPYING,
                ImportStatus.ENCRYPTING,
                ImportStatus.VERIFYING,
                ImportStatus.READY_TO_DELETE_ORIGINAL,
                ImportStatus.ORIGINAL_REMAINS,
            ),
            data.history.getValue(op.id),
        )
        assertEquals(item.id, op.mediaItemId)
        assertNull("source URI cleared at the terminal status", op.sourceUri)
        assertEquals(
            listOf("objects/${item.objectName}", "thumbs/${item.thumbnailName}").sorted(),
            vaultFiles(),
        )
        assertTrue(activeNames.beginScan().use { scan -> !scan.isProtected(item.objectName) })
    }

    @Test
    fun reportsPhasesAndAllowsCancelUntilRegistration() {
        val bytes = jpeg(300_000)
        val gated = GatedInputStream(bytes, gateAt = 100_000)
        source.entries["content://picker/1"] =
            FakeMediaSource.Entry(SourceMetadata(bytes.size.toLong(), "image/jpeg")) { gated }
        val thumbnailGate = java.util.concurrent.CountDownLatch(1)
        thumbnailer =
            ThumbnailGenerator { _, _ ->
                thumbnailGate.await(30, TimeUnit.SECONDS)
                THUMBNAIL.copyOf()
            }

        assertEquals(StartResult.STARTED, startImport("content://picker/1"))
        assertTrue(gated.reached.await(30, TimeUnit.SECONDS))
        val encrypting = awaitRunning(ImportPhase.ENCRYPTING)
        assertTrue(encrypting.cancellable)
        assertEquals(bytes.size.toLong(), encrypting.totalBytes)
        assertEquals(StartResult.BUSY, startImport("content://picker/1"))
        gated.release.countDown()

        val verifying = awaitRunning(ImportPhase.VERIFYING)
        assertTrue(verifying.cancellable)
        thumbnailGate.countDown()
        assertTrue(awaitResult() is ImportResult.Imported)
        importer.dismissResult()
        assertEquals(ImportState.Idle, importer.state.value)
    }

    @Test
    fun detectedTypeWinsAndProviderTypeIsTheFallback() {
        val bytes = jpeg(10_000)
        addSource("content://picker/1", bytes, SourceMetadata(bytes.size.toLong(), "video/mp4", durationMs = 5_000))
        assertTrue(import("content://picker/1") is ImportResult.Imported)
        assertEquals("image/jpeg", items().single().mimeType)
        assertEquals(MediaKind.IMAGE, items().single().kind)
        importer.dismissResult()

        val unknown = "unrecognized video container".toByteArray() + content(5_000)
        addSource("content://picker/2", unknown, SourceMetadata(null, "video/mp2t", durationMs = 7_000))
        val result = import("content://picker/2")
        val video = items().single { it.mimeType == "video/mp2t" }
        assertEquals(ImportResult.Imported(MediaKind.VIDEO, video.thumbnailName), result)
        assertEquals(7_000L, video.durationMs)
        assertEquals(unknown.size.toLong(), video.fileSize)
    }

    // endregion

    // region Failures leave nothing behind

    @Test
    fun sourceFailingMidStream() {
        val bytes = jpeg(300_000)
        source.entries["content://picker/1"] =
            FakeMediaSource.Entry(SourceMetadata(bytes.size.toLong(), "image/jpeg")) {
                FailingInputStream(bytes, 150_000, IOException("provider died"))
            }
        assertFailed(ImportFailure.SOURCE_UNREADABLE, import("content://picker/1"))
        assertNoVaultFiles()
    }

    @Test
    fun sourceThatCannotBeOpened() {
        assertFailed(ImportFailure.SOURCE_UNREADABLE, import("content://picker/missing"))
        assertNoVaultFiles()
    }

    @Test
    fun storageFullBeforeWriting() {
        probe.free = 0
        probe.allocatable = 0
        addSource("content://picker/1", jpeg(50_000))
        assertFailed(ImportFailure.STORAGE_FULL, import("content://picker/1"))
        assertEquals(emptyList<String>(), vaultFiles())
    }

    @Test
    fun storageFullDuringTheWrite() {
        decorator = { file -> failingAfter(file, 20_000) { FakeOutOfSpace() } }
        addSource("content://picker/1", jpeg(200_000))
        assertFailed(ImportFailure.STORAGE_FULL, import("content://picker/1"))
        assertNoVaultFiles()
    }

    @Test
    fun validationFailure() {
        decorator = { file -> corruptingAt(file, 50_000) }
        addSource("content://picker/1", jpeg(200_000))
        assertFailed(ImportFailure.VALIDATION_FAILED, import("content://picker/1"))
        assertNoVaultFiles()
    }

    @Test
    fun unsupportedTypeCreatesNoFile() {
        val pdf = "%PDF-1.7\n".toByteArray() + content(10_000)
        addSource("content://picker/1", pdf, SourceMetadata(pdf.size.toLong(), "application/pdf"))
        assertFailed(ImportFailure.UNSUPPORTED_TYPE, import("content://picker/1"))
        assertTrue("no vault directory was even created", layout.root.list()!!.isEmpty())
    }

    @Test
    fun emptySourceIsUnsupported() {
        addSource("content://picker/1", ByteArray(0), SourceMetadata(0, "image/jpeg"))
        assertFailed(ImportFailure.UNSUPPORTED_TYPE, import("content://picker/1"))
        assertTrue(layout.root.list()!!.isEmpty())
    }

    @Test
    fun userCancellation() {
        val bytes = jpeg(300_000)
        val gated = GatedInputStream(bytes, gateAt = 100_000)
        source.entries["content://picker/1"] =
            FakeMediaSource.Entry(SourceMetadata(bytes.size.toLong(), "image/jpeg")) { gated }
        assertEquals(StartResult.STARTED, startImport("content://picker/1"))
        assertTrue(gated.reached.await(30, TimeUnit.SECONDS))

        importer.cancel()
        gated.release.countDown()

        assertEquals(ImportResult.Cancelled, awaitResult())
        val op = onlyOperation()
        assertEquals(ImportStatus.FAILED, op.status)
        assertEquals(ImportErrorCodes.CANCELLED, op.errorCode)
        assertTrue(items().isEmpty())
        assertNoVaultFiles()
    }

    @Test
    fun lockDuringEncryptionInterruptsAndIsReconciledAtUnlock() {
        val bytes = jpeg(300_000)
        val gated = GatedInputStream(bytes, gateAt = 100_000)
        source.entries["content://picker/1"] =
            FakeMediaSource.Entry(SourceMetadata(bytes.size.toLong(), "image/jpeg")) { gated }
        assertEquals(StartResult.STARTED, startImport("content://picker/1"))
        assertTrue(gated.reached.await(30, TimeUnit.SECONDS))

        session.lock()
        gated.release.countDown()

        assertEquals(ImportResult.Interrupted, awaitResult())
        assertNoVaultFiles()
        // The database was closed by the lock: the row is still where the import stopped.
        assertEquals(ImportStatus.ENCRYPTING, onlyOperation().status)
        assertNull(importer.selectionToken())

        unlock()
        assertTrue(runBlocking { importer.reconcileOperations() })
        val op = onlyOperation()
        assertEquals(ImportStatus.FAILED, op.status)
        assertEquals(ImportErrorCodes.INTERRUPTED, op.errorCode)
        assertNull(op.sourceUri)
        // The result stays for the UI after unlocking (D2).
        assertEquals(ImportState.Finished(ImportResult.Interrupted), importer.state.value)
    }

    @Test
    fun lockAfterTheContentWasRenamedDeletesIt() {
        addSource("content://picker/1", jpeg(100_000))
        val inThumbnail = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        thumbnailer =
            ThumbnailGenerator { _, _ ->
                inThumbnail.countDown()
                release.await(30, TimeUnit.SECONDS)
                THUMBNAIL.copyOf()
            }
        assertEquals(StartResult.STARTED, startImport("content://picker/1"))
        assertTrue(inThumbnail.await(30, TimeUnit.SECONDS))
        assertEquals(1, layout.objectsDirectory.list()!!.size)

        session.lock()
        release.countDown()

        assertEquals(ImportResult.Interrupted, awaitResult())
        assertNoVaultFiles()
        assertTrue(items().isEmpty())
        assertEquals(ImportStatus.VERIFYING, onlyOperation().status)
    }

    @Test
    fun reconciliationSkipsTheImportInProgress() {
        val bytes = jpeg(300_000)
        val gated = GatedInputStream(bytes, gateAt = 100_000)
        source.entries["content://picker/1"] =
            FakeMediaSource.Entry(SourceMetadata(bytes.size.toLong(), "image/jpeg")) { gated }
        assertEquals(StartResult.STARTED, startImport("content://picker/1"))
        assertTrue(gated.reached.await(30, TimeUnit.SECONDS))

        assertTrue(runBlocking { importer.reconcileOperations() })
        assertEquals(ImportStatus.ENCRYPTING, onlyOperation().status)

        gated.release.countDown()
        assertTrue(awaitResult() is ImportResult.Imported)
        assertEquals(ImportStatus.ORIGINAL_REMAINS, onlyOperation().status)
    }

    @Test
    fun commitFailureKeepsTheFilesForMaintenance() {
        data.commitFailure = IllegalStateException("disk I/O error")
        addSource("content://picker/1", jpeg(50_000))
        assertFailed(ImportFailure.INTERNAL_ERROR, import("content://picker/1"))
        // The registration may have committed before failing: objects are left to orphan maintenance.
        assertEquals(1, layout.objectsDirectory.list()!!.size)
        assertEquals(0, layout.temporaryDirectory.list()!!.size)
    }

    // endregion

    // region Deduplication (D5)

    @Test
    fun duplicateContentIsLinkedToTheExistingItem() {
        val bytes = jpeg(80_000)
        addSource("content://picker/1", bytes)
        addSource("content://picker/2", bytes)
        val first = import("content://picker/1") as ImportResult.Imported
        importer.dismissResult()
        val filesAfterFirst = vaultFiles()

        val second = import("content://picker/2")

        val item = items().single()
        assertEquals(ImportResult.AlreadyInVault(MediaKind.IMAGE, first.thumbnailName), second)
        assertEquals(filesAfterFirst, vaultFiles())
        assertEquals("thumbnail skipped for a known duplicate", 1, thumbnailCalls.get())
        val ops =
            data.operations.operations.values
                .toList()
        assertEquals(2, ops.size)
        ops.forEach {
            assertEquals(ImportStatus.ORIGINAL_REMAINS, it.status)
            assertEquals(item.id, it.mediaItemId)
        }
    }

    @Test
    fun duplicateFoundOnlyInTheTransactionDiscardsTheNewObjects() {
        val bytes = jpeg(80_000)
        addSource("content://picker/1", bytes)
        addSource("content://picker/2", bytes)
        import("content://picker/1")
        importer.dismissResult()
        val filesAfterFirst = vaultFiles()
        data.hidePrecheck = true

        assertTrue(import("content://picker/2") is ImportResult.AlreadyInVault)
        assertEquals(filesAfterFirst, vaultFiles())
        assertEquals(1, items().size)
    }

    // endregion

    // region Thumbnail failures (D1)

    @Test
    fun missingThumbnailDoesNotFailTheImport() {
        thumbnailer = ThumbnailGenerator { _, _ -> null }
        addSource("content://picker/1", jpeg(20_000))
        assertEquals(ImportResult.Imported(MediaKind.IMAGE, null), import("content://picker/1"))
        assertNull(items().single().thumbnailName)
        assertEquals(0, layout.thumbnailsDirectory.list()!!.size)
    }

    @Test
    fun throwingOrOversizedThumbnailDoesNotFailTheImport() {
        thumbnailer = ThumbnailGenerator { _, _ -> throw IllegalStateException("decoder") }
        addSource("content://picker/1", jpeg(20_000, seed = 1))
        assertEquals(ImportResult.Imported(MediaKind.IMAGE, null), import("content://picker/1"))
        importer.dismissResult()

        thumbnailer = ThumbnailGenerator { _, _ -> ByteArray(MediaImporter.MAX_THUMBNAIL_BYTES + 1) }
        addSource("content://picker/2", jpeg(20_000, seed = 2))
        assertEquals(ImportResult.Imported(MediaKind.IMAGE, null), import("content://picker/2"))
        assertEquals(0, layout.thumbnailsDirectory.list()!!.size)
    }

    // endregion

    // region Selection across locks (D3)

    @Test
    fun selectionFromAnEarlierSessionIsDiscarded() {
        addSource("content://picker/1", jpeg(10_000))
        val token = checkNotNull(importer.selectionToken())
        session.lock()
        assertNull(importer.selectionToken())
        assertEquals(StartResult.DISCARDED, importer.start("content://picker/1", token))
        unlock()
        assertEquals(StartResult.DISCARDED, importer.start("content://picker/1", token))
        assertTrue(data.operations.operations.isEmpty())
        assertEquals(ImportState.Idle, importer.state.value)
    }

    // endregion

    @Test
    fun largeSourceIsStreamedWithLimitedHeap() {
        val maxHeap = Runtime.getRuntime().maxMemory()
        assertTrue("unit tests must run with a limited heap (build.gradle.kts)", maxHeap <= 300L * 1024 * 1024)
        // Default segment size, as in production.
        session.lock()
        keyset = ContentKeyset.generate()
        unlock()
        val size = 512L * 1024 * 1024
        assertTrue(size > maxHeap)
        val header = mp4Header()
        val expected = MessageDigest.getInstance("SHA-256")
        expected.update(header)
        GeneratedInputStream(size - header.size).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                expected.update(buffer, 0, count)
            }
        }
        thumbnailer = ThumbnailGenerator { _, _ -> null }
        source.entries["content://picker/big"] =
            FakeMediaSource.Entry(SourceMetadata(size, "video/mp4")) {
                SequenceInputStream(ByteArrayInputStream(header), GeneratedInputStream(size - header.size))
            }

        val result = import("content://picker/big")

        assertEquals(ImportResult.Imported(MediaKind.VIDEO, null), result)
        val item = items().single()
        assertEquals(size, item.fileSize)
        assertEquals("video/mp4", item.mimeType)
        assertArrayEquals(expected.digest(), data.media.hashes.getValue(item.id))
        assertNotNull(layout.objectFile(ObjectKind.CONTENT, item.objectName).takeIf { it.length() > size })
        assertEquals(0, layout.temporaryDirectory.list()!!.size)
    }

    private fun failingAfter(
        file: OutputStream,
        after: Int,
        failure: () -> IOException,
    ): OutputStream =
        object : FilterOutputStream(file) {
            var written = 0

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                if (written + len > after) throw failure()
                out.write(b, off, len)
                written += len
            }
        }

    private fun corruptingAt(
        file: OutputStream,
        position: Int,
    ): OutputStream =
        object : FilterOutputStream(file) {
            var written = 0

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                val copy = b.copyOfRange(off, off + len)
                if (position in written until written + len) {
                    copy[position - written] = (copy[position - written].toInt() xor 0x01).toByte()
                }
                out.write(copy)
                written += len
            }
        }

    private companion object {
        val THUMBNAIL: ByteArray = "RIFF....WEBPVP8 thumbnail".toByteArray()
    }
}
