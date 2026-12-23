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
    private lateinit var importer: MediaImporter<FakeHandle, String>
    private val deletion = FakeOriginalDeletion()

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
                deletion = deletion,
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
        assertEquals(ImportResult.Imported(item.id, MediaKind.IMAGE, item.thumbnailName, NOT_DELETABLE), result)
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
        assertEquals(ImportErrorCodes.DELETE_UNSUPPORTED, op.errorCode)
        assertTrue("an unsupported source is never probed nor requested", deletion.requests.isEmpty())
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
        assertEquals(ImportResult.Imported(video.id, MediaKind.VIDEO, video.thumbnailName, NOT_DELETABLE), result)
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
        assertEquals(
            ImportResult.AlreadyInVault(first.itemId, MediaKind.IMAGE, first.thumbnailName, NOT_DELETABLE),
            second,
        )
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
        assertEquals(ImportResult.Imported("m0", MediaKind.IMAGE, null, NOT_DELETABLE), import("content://picker/1"))
        assertNull(items().single().thumbnailName)
        assertEquals(0, layout.thumbnailsDirectory.list()!!.size)
    }

    @Test
    fun throwingOrOversizedThumbnailDoesNotFailTheImport() {
        thumbnailer = ThumbnailGenerator { _, _ -> throw IllegalStateException("decoder") }
        addSource("content://picker/1", jpeg(20_000, seed = 1))
        assertEquals(ImportResult.Imported("m0", MediaKind.IMAGE, null, NOT_DELETABLE), import("content://picker/1"))
        importer.dismissResult()

        thumbnailer = ThumbnailGenerator { _, _ -> ByteArray(MediaImporter.MAX_THUMBNAIL_BYTES + 1) }
        addSource("content://picker/2", jpeg(20_000, seed = 2))
        assertEquals(ImportResult.Imported("m1", MediaKind.IMAGE, null, NOT_DELETABLE), import("content://picker/2"))
        assertEquals(0, layout.thumbnailsDirectory.list()!!.size)
    }

    // endregion

    // region Vault deletion gate (ADR 0018, D4)

    @Test
    fun deletionHoldMakesNewImportsBusyUntilReleased() {
        addSource("content://picker/1", jpeg(1_000))
        val hold = checkNotNull(importer.holdIdle())
        assertEquals(StartResult.BUSY, startImport("content://picker/1"))
        assertEquals(ImportState.Idle, importer.state.value)
        hold.close()
        hold.close()
        import("content://picker/1")
        assertEquals(1, items().size)
    }

    @Test
    fun deletionIsRefusedWhileAnImportRunsOrItsResultIsOpen() {
        addSource("content://picker/1", jpeg(1_000))
        assertEquals(StartResult.STARTED, startImport("content://picker/1"))
        assertNull(importer.holdIdle())
        awaitResult()
        assertNull("the result dialog is still open", importer.holdIdle())
        importer.dismissResult()
        importer.holdIdle().use { assertNotNull(it) }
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

    // region Deletion of the original (ADR 0012)

    private fun deletable(
        uri: String,
        bytes: ByteArray = jpeg(60_000),
    ) {
        addSource(uri, bytes)
        deletion.targets[uri] = TARGET
    }

    private fun awaitOriginal(expected: OriginalState): ImportResult =
        runBlocking {
            withTimeout(30_000) {
                importer.state.first {
                    (it as? ImportState.Finished)?.result?.original == expected
                } as ImportState.Finished
            }.result
        }

    private fun awaitOperation(predicate: (dev.myvault.domain.model.ImportOperation) -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!predicate(onlyOperation())) {
            check(System.nanoTime() < deadline) { "operation did not reach the expected state: ${onlyOperation()}" }
            Thread.sleep(5)
        }
    }

    private fun offered(uri: String = "content://picker/1"): ImportResult {
        deletable(uri)
        val result = import(uri)
        assertEquals(OriginalState.Offered, result.original)
        return result
    }

    private fun requestDeletion(): String? = runBlocking { importer.requestOriginalDeletion() }

    @Test
    fun offerKeepsTheRowReadyUntilTheUserChoosesAndKeepRecordsIt() {
        val result = offered()
        val item = items().single()
        assertEquals(ImportResult.Imported(item.id, MediaKind.IMAGE, item.thumbnailName, OriginalState.Offered), result)
        val op = onlyOperation()
        assertEquals(ImportStatus.READY_TO_DELETE_ORIGINAL, op.status)
        assertEquals("the URI is kept while the offer is open", "content://picker/1", op.sourceUri)
        assertEquals(listOf("content://picker/1"), source.probes)

        addSource("content://picker/2", jpeg(10_000, seed = 3))
        assertEquals("one decision at a time", StartResult.BUSY, startImport("content://picker/2"))
        importer.dismissResult()
        assertEquals(
            "the offer is not dismissed by accident",
            OriginalState.Offered,
            importer.state.value.let {
                (it as ImportState.Finished).result.original
            },
        )
        importer.onDeletionAnswer(DeletionAnswer.CONFIRMED)
        assertEquals("no answer without a request", ImportStatus.READY_TO_DELETE_ORIGINAL, onlyOperation().status)

        importer.keepOriginal()

        assertEquals(ImportState.Idle, importer.state.value)
        awaitOperation { it.status == ImportStatus.ORIGINAL_REMAINS }
        assertEquals(ImportErrorCodes.ORIGINAL_KEPT, onlyOperation().errorCode)
        assertNull(onlyOperation().sourceUri)
        assertNull(requestDeletion())
        assertTrue(deletion.requests.isEmpty())
        assertArrayEquals(sha256(decrypt(ObjectKind.CONTENT, item.objectName)), data.media.hashes.getValue(item.id))
    }

    @Test
    fun confirmedDeletionIsCheckedAgainstTheSourceAndCompletes() {
        offered()
        val item = items().single()

        assertEquals("request:$TARGET", requestDeletion())

        assertEquals(listOf(TARGET), deletion.requests)
        assertEquals(OriginalState.Deleting, (importer.state.value as ImportState.Finished).result.original)
        assertEquals(ImportStatus.ORIGINAL_DELETE_REQUESTED, onlyOperation().status)
        assertNull("a second tap does nothing", requestDeletion())
        importer.dismissResult()
        assertTrue(importer.state.value is ImportState.Finished)

        // The system deleted the original: opening the source now reports FileNotFoundException.
        source.entries.remove("content://picker/1")
        importer.onDeletionAnswer(DeletionAnswer.CONFIRMED)

        awaitOriginal(OriginalState.Settled(OriginalOutcome.DELETED))
        val op = onlyOperation()
        assertEquals(ImportStatus.COMPLETED, op.status)
        assertNull(op.errorCode)
        assertNull(op.sourceUri)
        assertEquals(
            listOf(
                ImportStatus.READY_TO_DELETE_ORIGINAL,
                ImportStatus.ORIGINAL_DELETE_REQUESTED,
                ImportStatus.COMPLETED,
            ),
            data.history.getValue(op.id).takeLast(3),
        )
        assertTrue(decrypt(ObjectKind.CONTENT, item.objectName).isNotEmpty())
        importer.dismissResult()
        assertEquals(ImportState.Idle, importer.state.value)
    }

    @Test
    fun declinedDeletionKeepsTheOriginal() {
        offered()
        assertNotNull(requestDeletion())
        importer.onDeletionAnswer(DeletionAnswer.DECLINED)
        awaitOriginal(OriginalState.Settled(OriginalOutcome.DECLINED))
        assertEquals(ImportStatus.ORIGINAL_REMAINS, onlyOperation().status)
        assertEquals(ImportErrorCodes.DELETE_DECLINED, onlyOperation().errorCode)
        assertEquals(1, items().size)
    }

    @Test
    fun resultOkDoesNotProveTheDeletion() {
        offered()
        assertNotNull(requestDeletion())
        importer.onDeletionAnswer(DeletionAnswer.CONFIRMED)
        awaitOriginal(OriginalState.Settled(OriginalOutcome.FAILED))
        assertEquals(ImportStatus.ORIGINAL_REMAINS, onlyOperation().status)
        assertEquals(ImportErrorCodes.DELETE_FAILED, onlyOperation().errorCode)
    }

    @Test
    fun sourceThatCannotBeCheckedAfterTheRequestIsUnverified() {
        offered()
        assertNotNull(requestDeletion())
        source.presence["content://picker/1"] = SourcePresence.UNKNOWN
        importer.onDeletionAnswer(DeletionAnswer.CONFIRMED)
        awaitOriginal(OriginalState.Settled(OriginalOutcome.UNVERIFIED))
        assertEquals(ImportStatus.ORIGINAL_REMAINS, onlyOperation().status)
        assertEquals(ImportErrorCodes.DELETE_UNVERIFIED, onlyOperation().errorCode)
    }

    @Test
    fun requestThatCannotBeCreatedIsCheckedLikeAnyOtherResult() {
        offered()
        deletion.createFailure = IllegalArgumentException("not a media item")
        assertNull(requestDeletion())
        assertEquals(
            OriginalState.Settled(OriginalOutcome.FAILED),
            (importer.state.value as ImportState.Finished).result.original,
        )
        val op = onlyOperation()
        assertEquals(ImportStatus.ORIGINAL_REMAINS, op.status)
        assertEquals(ImportErrorCodes.DELETE_FAILED, op.errorCode)
        assertTrue(ImportStatus.ORIGINAL_DELETE_REQUESTED in data.history.getValue(op.id))
    }

    @Test
    fun dialogThatCouldNotBeShownIsAFailureWhenTheSourceRemains() {
        offered()
        assertNotNull(requestDeletion())
        importer.onDeletionAnswer(DeletionAnswer.NOT_SHOWN)
        awaitOriginal(OriginalState.Settled(OriginalOutcome.FAILED))
        assertEquals(ImportErrorCodes.DELETE_FAILED, onlyOperation().errorCode)
    }

    @Test
    fun sourceGoneOrUncheckableBeforeTheOfferIsNotOffered() {
        deletable("content://picker/1")
        source.presence["content://picker/1"] = SourcePresence.GONE
        val result = import("content://picker/1")
        assertEquals(OriginalState.Settled(OriginalOutcome.SOURCE_GONE), result.original)
        assertEquals(ImportStatus.ORIGINAL_REMAINS, onlyOperation().status)
        assertEquals(ImportErrorCodes.SOURCE_GONE, onlyOperation().errorCode)
        importer.dismissResult()

        deletable("content://picker/2", jpeg(30_000, seed = 9))
        source.presence["content://picker/2"] = SourcePresence.UNKNOWN
        assertEquals(OriginalState.Settled(OriginalOutcome.SOURCE_GONE), import("content://picker/2").original)
        assertTrue(deletion.requests.isEmpty())
    }

    @Test
    fun sourceGoneWhenTheUserTapsDeleteIsNotRequested() {
        offered()
        source.entries.remove("content://picker/1")
        assertNull(requestDeletion())
        assertEquals(
            OriginalState.Settled(OriginalOutcome.SOURCE_GONE),
            (importer.state.value as ImportState.Finished).result.original,
        )
        val op = onlyOperation()
        assertEquals(ImportStatus.ORIGINAL_REMAINS, op.status)
        assertEquals(ImportErrorCodes.SOURCE_GONE, op.errorCode)
        assertTrue(ImportStatus.ORIGINAL_DELETE_REQUESTED !in data.history.getValue(op.id))
        assertTrue(deletion.requests.isEmpty())
    }

    @Test
    fun duplicateIsOfferedOnlyAfterTheExistingCopyIsReadInFull() {
        val bytes = jpeg(150_000)
        addSource("content://picker/1", bytes)
        import("content://picker/1")
        importer.dismissResult()
        deletable("content://picker/2", bytes)

        val result = import("content://picker/2")

        assertEquals(
            ImportResult.AlreadyInVault(
                items().single().id,
                MediaKind.IMAGE,
                items().single().thumbnailName,
                OriginalState.Offered,
            ),
            result,
        )
        assertEquals(1, items().size)
    }

    @Test
    fun duplicateWithACorruptedExistingCopyIsNotOffered() {
        val bytes = jpeg(150_000)
        addSource("content://picker/1", bytes)
        import("content://picker/1")
        importer.dismissResult()
        val existing = layout.objectFile(ObjectKind.CONTENT, items().single().objectName)
        val raw = existing.readBytes()
        raw[raw.size / 2] = (raw[raw.size / 2].toInt() xor 0x01).toByte()
        existing.writeBytes(raw)
        deletable("content://picker/2", bytes)

        val result = import("content://picker/2")

        assertEquals(OriginalState.Settled(OriginalOutcome.COPY_UNVERIFIED), result.original)
        val op =
            data.operations.operations.values
                .last()
        assertEquals(ImportStatus.ORIGINAL_REMAINS, op.status)
        assertEquals(ImportErrorCodes.VALIDATION_FAILED, op.errorCode)
        importer.dismissResult()

        existing.delete()
        deletable("content://picker/3", bytes)
        assertEquals(OriginalState.Settled(OriginalOutcome.COPY_UNVERIFIED), import("content://picker/3").original)
        assertTrue(deletion.requests.isEmpty())
    }

    @Test
    fun lockDropsTheOfferAndUnlockClosesTheRow() {
        offered()
        session.lock()
        awaitOriginal(OriginalState.Settled(OriginalOutcome.LOCKED))
        assertEquals(
            "the database is closed: the row waits for the next unlock",
            ImportStatus.READY_TO_DELETE_ORIGINAL,
            onlyOperation().status,
        )

        unlock()
        assertNull("the offer does not survive the lock", requestDeletion())
        assertTrue(runBlocking { importer.reconcileOperations() })
        val op = onlyOperation()
        assertEquals(ImportStatus.ORIGINAL_REMAINS, op.status)
        assertNull(op.errorCode)
        assertNull(op.sourceUri)
        assertTrue(deletion.requests.isEmpty())
        importer.dismissResult()
        assertEquals(ImportState.Idle, importer.state.value)
    }

    @Test
    fun answerAfterALockIsDroppedAndReconciliationChecksTheSource() {
        offered()
        assertNotNull(requestDeletion())
        session.lock()
        awaitOriginal(OriginalState.Settled(OriginalOutcome.LOCKED_DURING_DELETION))

        source.entries.remove("content://picker/1")
        importer.onDeletionAnswer(DeletionAnswer.CONFIRMED)
        unlock()
        importer.onDeletionAnswer(DeletionAnswer.CONFIRMED)
        Thread.sleep(100)
        assertEquals(ImportStatus.ORIGINAL_DELETE_REQUESTED, onlyOperation().status)

        assertTrue(runBlocking { importer.reconcileOperations() })
        assertEquals(ImportStatus.COMPLETED, onlyOperation().status)
        assertNull(onlyOperation().sourceUri)
    }

    @Test
    fun reconciliationSkipsTheOpenOfferOfThisSession() {
        offered()
        assertTrue(runBlocking { importer.reconcileOperations() })
        assertEquals(ImportStatus.READY_TO_DELETE_ORIGINAL, onlyOperation().status)
        assertNotNull(requestDeletion())
        assertTrue(runBlocking { importer.reconcileOperations() })
        assertEquals(ImportStatus.ORIGINAL_DELETE_REQUESTED, onlyOperation().status)
    }

    @Test
    fun lockWhileTheOfferIsBeingPreparedLeavesNoOffer() {
        val bytes = jpeg(60_000)
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        addSource("content://picker/1", bytes)
        deletion.targets["content://picker/1"] = TARGET
        source.presence["content://picker/1"] = SourcePresence.PRESENT
        val blockingSource =
            object : MediaSource by source {
                override fun probe(uri: String): SourcePresence {
                    entered.countDown()
                    release.await(30, TimeUnit.SECONDS)
                    return source.probe(uri)
                }
            }
        session.lock()
        importer =
            MediaImporter(
                session = session,
                catalogOf = { FakeImportCatalog(it) },
                store = store,
                source = blockingSource,
                thumbnails = { _, _ -> null },
                deletion = deletion,
                scope = scope,
                dispatcher = Dispatchers.IO,
            )
        unlock()
        assertEquals(StartResult.STARTED, startImport("content://picker/1"))
        assertTrue(entered.await(30, TimeUnit.SECONDS))

        session.lock()
        release.countDown()

        assertEquals(OriginalState.Settled(OriginalOutcome.LOCKED), awaitResult().original)
        assertEquals(ImportStatus.READY_TO_DELETE_ORIGINAL, onlyOperation().status)
        unlock()
        assertNull(requestDeletion())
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

        assertEquals(ImportResult.Imported(items().single().id, MediaKind.VIDEO, null, NOT_DELETABLE), result)
        val item = items().single()
        assertEquals(size, item.fileSize)
        assertEquals("video/mp4", item.mimeType)
        assertArrayEquals(expected.digest(), data.media.hashes.getValue(item.id))
        assertNotNull(layout.objectFile(ObjectKind.CONTENT, item.objectName).takeIf { it.length() > size })
        assertEquals(0, layout.temporaryDirectory.list()!!.size)
    }

    // region Batches (ADR 0020, D1/D2)

    private fun startBatch(uris: List<String>): StartResult =
        importer.start(uris, checkNotNull(importer.selectionToken()))

    private fun awaitResults(): List<ImportResult> =
        runBlocking {
            withTimeout(120_000) {
                importer.state.first { it is ImportState.Finished } as ImportState.Finished
            }.results
        }

    private fun awaitResults(predicate: (List<ImportResult>) -> Boolean): List<ImportResult> =
        runBlocking {
            withTimeout(30_000) {
                importer.state.first { it is ImportState.Finished && predicate(it.results) } as ImportState.Finished
            }.results
        }

    private fun operationsInOrder() =
        data.operations.operations.values
            .toList()

    @Test
    fun batchRunsInSelectionOrderAndCreatesEachOperationAtItsTurn() {
        addSource("content://picker/1", jpeg(40_000, seed = 1))
        val second = jpeg(200_000, seed = 2)
        val gated = GatedInputStream(second, gateAt = 50_000)
        source.entries["content://picker/2"] =
            FakeMediaSource.Entry(SourceMetadata(second.size.toLong(), "image/jpeg")) { gated }
        addSource("content://picker/3", jpeg(30_000, seed = 3))

        assertEquals(
            StartResult.STARTED,
            startBatch(
                listOf("content://picker/1", "content://picker/2", "content://picker/missing", "content://picker/3"),
            ),
        )
        assertTrue(gated.reached.await(30, TimeUnit.SECONDS))
        val running = awaitRunning(ImportPhase.ENCRYPTING)
        assertEquals(1, running.itemIndex)
        assertEquals(4, running.itemCount)
        assertTrue(running.canCancel)
        assertEquals("only the items reached so far have an operation", 2, data.operations.operations.size)
        assertEquals(StartResult.BUSY, startBatch(listOf("content://picker/3")))
        gated.release.countDown()

        val results = awaitResults()
        assertEquals(4, results.size)
        assertTrue(results[0] is ImportResult.Imported)
        assertTrue(results[1] is ImportResult.Imported)
        assertEquals(ImportResult.Failed(ImportFailure.SOURCE_UNREADABLE), results[2])
        assertTrue(results[3] is ImportResult.Imported)
        assertEquals(3, items().size)
        val ops = operationsInOrder()
        assertEquals(4, ops.size)
        assertEquals(
            listOf(
                ImportStatus.ORIGINAL_REMAINS,
                ImportStatus.ORIGINAL_REMAINS,
                ImportStatus.FAILED,
                ImportStatus.ORIGINAL_REMAINS,
            ),
            ops.map { it.status },
        )
        assertTrue("source URIs cleared at terminal states", ops.all { it.sourceUri == null })
        assertTrue(deletion.batches.isEmpty())
        importer.dismissResult()
        assertEquals(ImportState.Idle, importer.state.value)
    }

    @Test
    fun cancelKeepsTheFinishedItemsAndCleansThePartialOne() {
        addSource("content://picker/1", jpeg(40_000, seed = 1))
        val second = jpeg(300_000, seed = 2)
        val gated = GatedInputStream(second, gateAt = 100_000)
        source.entries["content://picker/2"] =
            FakeMediaSource.Entry(SourceMetadata(second.size.toLong(), "image/jpeg")) { gated }
        addSource("content://picker/3", jpeg(30_000, seed = 3))

        assertEquals(
            StartResult.STARTED,
            startBatch(listOf("content://picker/1", "content://picker/2", "content://picker/3")),
        )
        assertTrue(gated.reached.await(30, TimeUnit.SECONDS))
        importer.cancel()
        gated.release.countDown()

        val results = awaitResults()
        assertTrue(results[0] is ImportResult.Imported)
        assertEquals(listOf(ImportResult.Cancelled, ImportResult.Cancelled), results.drop(1))
        val item = items().single()
        assertEquals(
            "only the finished item's objects remain",
            listOf("objects/${item.objectName}", "thumbs/${item.thumbnailName}").sorted(),
            vaultFiles(),
        )
        val ops = operationsInOrder()
        assertEquals("the third item never started", 2, ops.size)
        assertEquals(ImportStatus.FAILED, ops[1].status)
        assertEquals(ImportErrorCodes.CANCELLED, ops[1].errorCode)
    }

    @Test
    fun cancelWhileRegisteringStopsTheBatchAfterTheCurrentItem() {
        addSource("content://picker/1", jpeg(40_000, seed = 1))
        addSource("content://picker/2", jpeg(40_000, seed = 2))
        val reached = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        data.commitHook = {
            data.commitHook = null
            reached.countDown()
            release.await(30, TimeUnit.SECONDS)
        }

        assertEquals(StartResult.STARTED, startBatch(listOf("content://picker/1", "content://picker/2")))
        assertTrue(reached.await(30, TimeUnit.SECONDS))
        val registering = importer.state.value as ImportState.Running
        assertEquals(false, registering.cancellable)
        assertTrue("items remain, so the batch can still be cancelled", registering.canCancel)
        importer.cancel()
        val stopping = importer.state.value as ImportState.Running
        assertTrue(stopping.stopRequested)
        assertEquals(false, stopping.canCancel)
        release.countDown()

        val results = awaitResults()
        assertTrue("the registration completed", results[0] is ImportResult.Imported)
        assertEquals(ImportResult.Cancelled, results[1])
        assertEquals(1, items().size)
        assertEquals(1, data.operations.operations.size)
    }

    @Test
    fun lockCancelsTheBatchAndTheRestIsInterrupted() {
        addSource("content://picker/1", jpeg(40_000, seed = 1))
        val second = jpeg(300_000, seed = 2)
        val gated = GatedInputStream(second, gateAt = 100_000)
        source.entries["content://picker/2"] =
            FakeMediaSource.Entry(SourceMetadata(second.size.toLong(), "image/jpeg")) { gated }
        addSource("content://picker/3", jpeg(30_000, seed = 3))

        assertEquals(
            StartResult.STARTED,
            startBatch(listOf("content://picker/1", "content://picker/2", "content://picker/3")),
        )
        assertTrue(gated.reached.await(30, TimeUnit.SECONDS))
        session.lock()
        gated.release.countDown()

        val results = awaitResults()
        assertTrue(results[0] is ImportResult.Imported)
        assertEquals(listOf(ImportResult.Interrupted, ImportResult.Interrupted), results.drop(1))
        unlock()
        runBlocking { assertTrue(importer.reconcileOperations()) }
        val ops = operationsInOrder()
        assertEquals(2, ops.size)
        assertEquals(ImportStatus.FAILED, ops[1].status)
        assertEquals(ImportErrorCodes.INTERRUPTED, ops[1].errorCode)
        assertEquals(1, items().size)
    }

    private fun deletableBatch(count: Int): List<String> =
        (1..count).map { index ->
            val uri = "content://picker/b$index"
            addSource(uri, jpeg(30_000, seed = 10 + index))
            deletion.targets[uri] = "content://media/external/images/media/${100 + index}"
            uri
        }

    @Test
    fun oneSystemRequestForEveryDeletableOriginalThenEachSourceIsChecked() {
        val uris = deletableBatch(3)
        addSource("content://picker/plain", jpeg(30_000, seed = 50))

        assertEquals(StartResult.STARTED, startBatch(uris + "content://picker/plain"))
        val results = awaitResults()
        assertEquals(List(3) { OriginalState.Offered } + NOT_DELETABLE, results.map { it.original })
        assertEquals("one decision at a time", StartResult.BUSY, startBatch(listOf("content://picker/plain")))
        importer.dismissResult()
        assertTrue("the offer is not dismissed by accident", importer.state.value is ImportState.Finished)

        val request = requestDeletion()
        assertEquals(
            "request:" + (101..103).joinToString(",") { "content://media/external/images/media/$it" },
            request,
        )
        assertEquals("a single system request", 1, deletion.batches.size)
        assertEquals(List(3) { OriginalState.Deleting } + NOT_DELETABLE, awaitResults().map { it.original })
        assertNull("a second tap does nothing", requestDeletion())

        // The user confirmed; two originals are gone and one is still there.
        source.entries.remove(uris[0])
        source.entries.remove(uris[2])
        importer.onDeletionAnswer(DeletionAnswer.CONFIRMED)

        val settled = awaitResults { list -> list.none { it.original == OriginalState.Deleting } }
        assertEquals(
            listOf(
                OriginalState.Settled(OriginalOutcome.DELETED),
                OriginalState.Settled(OriginalOutcome.FAILED),
                OriginalState.Settled(OriginalOutcome.DELETED),
                NOT_DELETABLE,
            ),
            settled.map { it.original },
        )
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (operationsInOrder().any { it.status == ImportStatus.ORIGINAL_DELETE_REQUESTED }) {
            check(System.nanoTime() < deadline)
            Thread.sleep(5)
        }
        val ops = operationsInOrder()
        assertEquals(
            listOf(
                ImportStatus.COMPLETED,
                ImportStatus.ORIGINAL_REMAINS,
                ImportStatus.COMPLETED,
                ImportStatus.ORIGINAL_REMAINS,
            ),
            ops.map { it.status },
        )
        assertEquals(ImportErrorCodes.DELETE_FAILED, ops[1].errorCode)
        assertEquals(ImportErrorCodes.DELETE_UNSUPPORTED, ops[3].errorCode)
        assertEquals("the vault copies are never touched", 4, items().size)
        importer.dismissResult()
        assertEquals(ImportState.Idle, importer.state.value)
    }

    @Test
    fun sourceGoneBeforeTheBatchRequestIsLeftOut() {
        val uris = deletableBatch(2)
        assertEquals(StartResult.STARTED, startBatch(uris))
        awaitResults()
        source.entries.remove(uris[0])

        assertEquals("request:content://media/external/images/media/102", requestDeletion())
        importer.onDeletionAnswer(DeletionAnswer.DECLINED)

        val settled = awaitResults { list -> list.none { it.original == OriginalState.Deleting } }
        assertEquals(
            listOf(
                OriginalState.Settled(OriginalOutcome.SOURCE_GONE),
                OriginalState.Settled(OriginalOutcome.DECLINED),
            ),
            settled.map { it.original },
        )
        assertEquals(listOf(listOf("content://media/external/images/media/102")), deletion.batches)
    }

    @Test
    fun keepingTheOriginalsOfABatchKeepsTheSummaryOpen() {
        val uris = deletableBatch(2)
        assertEquals(StartResult.STARTED, startBatch(uris))
        awaitResults()

        importer.keepOriginal()

        val results = (importer.state.value as ImportState.Finished).results
        assertEquals(List(2) { OriginalState.Settled(OriginalOutcome.KEPT) }, results.map { it.original })
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (operationsInOrder().any { it.status != ImportStatus.ORIGINAL_REMAINS }) {
            check(System.nanoTime() < deadline)
            Thread.sleep(5)
        }
        assertTrue(operationsInOrder().all { it.errorCode == ImportErrorCodes.ORIGINAL_KEPT })
        assertNull(requestDeletion())
        assertTrue(deletion.batches.isEmpty())
        importer.dismissResult()
        assertEquals(ImportState.Idle, importer.state.value)
    }

    @Test
    fun aDuplicateInsideTheBatchIsOfferedAfterTheExistingCopyIsReRead() {
        val bytes = jpeg(30_000, seed = 77)
        addSource("content://picker/d1", bytes)
        addSource("content://picker/d2", bytes)
        deletion.targets["content://picker/d1"] = "content://media/external/images/media/201"
        deletion.targets["content://picker/d2"] = "content://media/external/images/media/202"

        assertEquals(StartResult.STARTED, startBatch(listOf("content://picker/d1", "content://picker/d2")))
        val results = awaitResults()

        assertTrue(results[0] is ImportResult.Imported)
        val duplicate = results[1] as ImportResult.AlreadyInVault
        assertEquals(results[0].thumbnail?.itemId, duplicate.itemId)
        assertEquals(OriginalState.Offered, duplicate.original)
        assertEquals(1, items().size)
        assertEquals(
            "request:content://media/external/images/media/201,content://media/external/images/media/202",
            requestDeletion(),
        )
    }

    @Test
    fun lockWithTheBatchOfferOpenSettlesEveryOfferedItem() {
        val uris = deletableBatch(2)
        assertEquals(StartResult.STARTED, startBatch(uris))
        awaitResults()

        session.lock()

        val settled = awaitResults { list -> list.none { it.original == OriginalState.Offered } }
        assertEquals(List(2) { OriginalState.Settled(OriginalOutcome.LOCKED) }, settled.map { it.original })
        unlock()
        runBlocking { assertTrue(importer.reconcileOperations()) }
        assertTrue(operationsInOrder().all { it.status == ImportStatus.ORIGINAL_REMAINS })
        importer.dismissResult()
        assertEquals(ImportState.Idle, importer.state.value)
    }

    @Test
    fun anEmptySelectionStartsNothing() {
        assertEquals(StartResult.DISCARDED, startBatch(emptyList()))
        assertEquals(ImportState.Idle, importer.state.value)
    }

    // endregion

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

        /** Test sources are not MediaStore items unless registered in [FakeOriginalDeletion.targets]. */
        val NOT_DELETABLE = OriginalState.Settled(OriginalOutcome.UNSUPPORTED)

        const val TARGET = "content://media/external/images/media/41"
    }
}
