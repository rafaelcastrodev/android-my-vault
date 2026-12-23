package dev.myvault.data.media

import dev.myvault.core.crypto.ContentKeyset
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.TEST_SEGMENT_SIZE
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.crypto.content
import dev.myvault.core.security.UnlockedVaultKeys
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.ActiveObjectNames
import dev.myvault.core.storage.FakeClassifier
import dev.myvault.core.storage.FakeSpaceProbe
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.core.storage.SpacePolicy
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.domain.model.ContentHash
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaStatus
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Export flow (ADR 0021) with the real object store on disk and an in-memory gallery. */
class MediaExporterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = mutableListOf<String>()
    private val gallery = FakeSharedGallery(events)
    private val repository = InMemoryMediaRepository()
    private val deletion = TestDeleter(files = RecordingMediaFiles(events))
    private val keyset = ContentKeyset.generate(TEST_SEGMENT_SIZE)
    private lateinit var layout: VaultStorageLayout
    private lateinit var store: VaultObjectStore
    private lateinit var session: VaultSession<AutoCloseable>
    private lateinit var exporter: MediaExporter<AutoCloseable>

    @Before
    fun setUp() {
        layout = VaultStorageLayout(folder.newFolder("vault"))
        store =
            VaultObjectStore(
                layout = layout,
                spacePolicy = SpacePolicy(FakeSpaceProbe()),
                errors = FakeClassifier,
                activeNames = ActiveObjectNames(),
                names = ObjectNameGenerator(),
                dispatcher = Dispatchers.IO,
                syncDirectory = {},
                outputDecorator = { it },
            )
        session = VaultSession(openDatabase = { AutoCloseable {} }, closeScope = scope)
        unlock()
        exporter = exporter()
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun exporter() =
        MediaExporter(
            session = session,
            mediaOf = { repository },
            store = store,
            gallery = gallery,
            naming = ExportNaming({ null }) { ZoneOffset.UTC },
            deleter = deletion.deleter,
            scope = scope,
            dispatcher = Dispatchers.IO,
            progressStepBytes = 1,
        )

    private fun unlock() =
        runBlocking {
            assertEquals(
                VaultSession.OpenResult.OPENED,
                session.open(session.currentGeneration(), UnlockedVaultKeys(keyset, ByteArray(32))),
            )
        }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** Stores [bytes] in the vault as item [id]; [hash] is what the import recorded. */
    private fun seed(
        id: String,
        bytes: ByteArray = content(SIZE + id.hashCode() % 1000),
        kind: MediaKind = MediaKind.IMAGE,
        hash: ByteArray? = sha256(bytes),
    ): ByteArray {
        val name =
            runBlocking {
                store.reserve(ObjectKind.CONTENT).use { reservation ->
                    store.write(reservation, VaultObjectCipher(keyset), bytes.size.toLong(), bytes.inputStream())
                    reservation.name
                }
            }
        repository.put(
            media(id, DATE, kind).copy(
                objectName = name,
                fileSize = bytes.size.toLong(),
                contentSha256 = hash?.let(::ContentHash),
            ),
        )
        return bytes
    }

    private fun item(id: String): MediaItem? = runBlocking { repository.get(id) }

    private fun start(
        vararg ids: String,
        removeAfter: Boolean = false,
    ) = assertTrue(exporter.start(linkedSetOf(*ids), removeAfter, checkNotNull(exporter.sessionToken())))

    private fun await(): ExportReport =
        runBlocking {
            withTimeout(20_000) {
                (exporter.state.first { it is ExportState.Finished } as ExportState.Finished).report
            }
        }

    private fun export(
        vararg ids: String,
        removeAfter: Boolean = false,
    ): ExportReport {
        start(*ids, removeAfter = removeAfter)
        return await()
    }

    private fun recorded(): List<String> = synchronized(events) { events.toList() }

    @Test
    fun publishesOnlyAfterTheCopyWasWrittenAndReadBack() {
        val photo = seed("a")
        val video = seed("b", kind = MediaKind.VIDEO)

        val report = export("a", "b")

        val perItem = listOf("space", "insert", "write", "open", "publish")
        assertEquals(listOf("leftovers") + perItem + perItem, recorded())
        assertEquals(listOf("IMG_20240309_150405.jpg", "VID_20240309_150405.mp4"), gallery.published.map { it.name })
        assertEquals(listOf("image/jpeg", "video/mp4"), gallery.published.map { it.mimeType })
        assertArrayEquals(photo, gallery.published[0].bytes)
        assertArrayEquals(video, gallery.published[1].bytes)
        assertEquals(
            ExportReport(2, 2, emptyMap(), null, ExportRemoval.NotRequested, setOf("a", "b")),
            report,
        )
        assertEquals(0, report.notReached)
        assertNotNull(item("a"))
        assertNotNull(item("b"))
    }

    @Test
    fun aFailureInAnyStepLeavesNoPendingItemAndKeepsTheVaultItem() {
        seed("a")
        for (step in FakeSharedGallery.Step.entries) {
            for ((error, reason) in FakeSharedGallery.REASONS) {
                gallery.failures.clear()
                gallery.failures[step] = error
                synchronized(events) { events.clear() }

                val report = export("a", removeAfter = true)

                val case = "$step/$reason"
                assertEquals(case, mapOf(reason to 1), report.failures)
                assertEquals(case, 0, report.exported)
                assertTrue(case, gallery.items.isEmpty())
                val inserted = step != FakeSharedGallery.Step.SPACE && step != FakeSharedGallery.Step.INSERT
                assertEquals(case, inserted, "delete" in recorded())
                assertEquals(case, ExportRemoval.Done(0, 0, filesPending = false), report.removal)
                assertNotNull(case, item("a"))
                exporter.dismissResult()
            }
        }
    }

    @Test
    fun aHashThatDiffersFromTheImportIsNotPublished() {
        seed("a", hash = ByteArray(32) { 7 })
        val report = export("a", removeAfter = true)
        assertEquals(mapOf(ExportFailure.VALIDATION_FAILED to 1), report.failures)
        assertTrue(gallery.items.isEmpty())
        assertFalse("publish" in recorded())
        assertNotNull(item("a"))
    }

    @Test
    fun aFileThatReadsBackDifferentIsNotPublished() {
        // No recorded hash (schema v1): the comparison with the vault's bytes still applies.
        seed("a", hash = null)
        val damages =
            listOf<(ByteArray) -> ByteArray>(
                { bytes -> bytes.copyOf().also { it[bytes.size / 2] = (it[bytes.size / 2] + 1).toByte() } },
                { bytes -> bytes.copyOf(bytes.size - 1) },
                { bytes -> bytes + 0 },
            )
        for (damage in damages) {
            gallery.stored = damage
            assertEquals(mapOf(ExportFailure.VALIDATION_FAILED to 1), export("a").failures)
            assertTrue(gallery.items.isEmpty())
            exporter.dismissResult()
        }
        assertFalse("publish" in recorded())
    }

    @Test
    fun anItemWithoutARecordedHashIsExported() {
        val bytes = seed("a", hash = null)
        assertEquals(1, export("a").exported)
        assertArrayEquals(bytes, gallery.published.single().bytes)
    }

    @Test
    fun aDamagedOrMissingVaultCopyIsNotPublishedAndTheBatchGoesOn() {
        seed("damaged")
        seed("missing")
        seed("broken")
        seed("good")
        val damaged = layout.objectFile(ObjectKind.CONTENT, checkNotNull(item("damaged")).objectName)
        damaged.writeBytes(damaged.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        layout.objectFile(ObjectKind.CONTENT, checkNotNull(item("missing")).objectName).delete()
        repository.put(checkNotNull(item("broken")).copy(status = MediaStatus.ERROR))

        val report = export("damaged", "missing", "broken", "gone", "good", removeAfter = true)

        assertEquals(mapOf(ExportFailure.UNREADABLE to 4), report.failures)
        assertEquals(1, gallery.items.size)
        assertEquals(setOf("good"), report.exportedIds)
        assertEquals(setOf("good"), report.removedIds)
        assertEquals(ExportRemoval.Done(1, 0, filesPending = false), report.removal)
        assertNull(item("good"))
        for (kept in listOf("damaged", "missing", "broken")) assertNotNull(item(kept))
    }

    @Test
    fun cancellingMidItemDeletesThePendingCopyKeepsThePublishedOnesAndRemovesNothing() {
        listOf("a", "b", "c").forEach { seed(it) }
        gallery.onBlock = { index, _ -> if (index == 1) exporter.cancel() }

        val report = export("a", "b", "c", removeAfter = true)

        assertEquals(ExportStop.CANCELLED, report.stop)
        assertEquals(1, report.exported)
        assertEquals(2, report.notReached)
        assertTrue(report.failures.isEmpty())
        assertEquals(ExportRemoval.Interrupted, report.removal)
        assertEquals(setOf("a"), report.exportedIds)
        assertEquals(1, gallery.items.size)
        assertTrue(gallery.pending.isEmpty())
        assertTrue(repository.deletes.isEmpty())
    }

    @Test
    fun aLockMidItemStopsTheBatchAndTheReportHasNoIds() {
        listOf("a", "b", "c").forEach { seed(it) }
        gallery.onBlock = { index, _ -> if (index == 1) session.lock() }

        val report = export("a", "b", "c", removeAfter = true)

        assertEquals(ExportStop.LOCKED, report.stop)
        assertEquals(1, report.exported)
        assertEquals(2, report.notReached)
        assertEquals(ExportRemoval.Interrupted, report.removal)
        assertTrue(report.exportedIds.isEmpty())
        assertEquals(1, gallery.items.size)
        assertTrue(gallery.pending.isEmpty())
        assertTrue(repository.deletes.isEmpty())
    }

    @Test
    fun aLockBeforeTheRemovalRemovesNothing() {
        listOf("a", "b").forEach { seed(it) }
        gallery.onConfirm = {
            session.lock()
            true
        }
        val report = export("a", "b", removeAfter = true)
        assertEquals(ExportStop.LOCKED, report.stop)
        assertEquals(2, report.exported)
        assertEquals(ExportRemoval.Interrupted, report.removal)
        assertEquals(2, gallery.published.size)
        assertTrue(repository.deletes.isEmpty())
    }

    @Test
    fun aLockAfterTheResultTakesTheIdsOffIt() {
        seed("a")
        assertEquals(setOf("a"), export("a", removeAfter = true).removedIds)
        session.lock()
        val report =
            runBlocking {
                withTimeout(5_000) {
                    exporter.state
                        .first { (it as? ExportState.Finished)?.report?.exportedIds?.isEmpty() == true }
                        .let { (it as ExportState.Finished).report }
                }
            }
        assertTrue(report.removedIds.isEmpty())
        assertEquals(1, report.exported)
        assertEquals(ExportRemoval.Done(1, 0, filesPending = false), report.removal)
    }

    @Test
    fun theRemovalRunsOnceAfterEveryPublicationAndConfirmation() {
        listOf("a", "b").forEach { seed(it) }
        repository.onWrite = { synchronized(events) { events += "db" } }

        val report = export("a", "b", removeAfter = true)

        val tail = recorded().dropWhile { it != "confirm" }
        assertEquals(listOf("confirm", "confirm", "db"), tail.take(3))
        assertFalse("publish" in tail)
        assertEquals(listOf(setOf("a", "b")), repository.deletes)
        assertEquals(ExportRemoval.Done(2, 0, filesPending = false), report.removal)
        assertEquals(setOf("a", "b"), report.removedIds)
        assertEquals(2, gallery.published.size)
    }

    @Test
    fun aCopyThatVanishedBeforeTheRemovalKeepsItsVaultItem() {
        listOf("a", "b").forEach { seed(it) }
        gallery.onConfirm = { it.reference != "copy0" }

        val report = export("a", "b", removeAfter = true)

        assertEquals(ExportRemoval.Done(1, unconfirmed = 1, filesPending = false), report.removal)
        assertEquals(setOf("b"), report.removedIds)
        assertNotNull(item("a"))
        assertNull(item("b"))
    }

    @Test
    fun aBusyImporterOrAFailedDeletionKeepsTheItemsAndTheCopies() {
        seed("a")
        deletion.gate.idle = false
        assertEquals(ExportRemoval.ImportBusy, export("a", removeAfter = true).removal)
        exporter.dismissResult()

        deletion.gate.idle = true
        repository.deleteFailure = IOException("disk")
        val failed = export("a", removeAfter = true)
        assertEquals(ExportRemoval.Failed, failed.removal)
        assertTrue(failed.removedIds.isEmpty())
        assertEquals(1, failed.exported)

        assertNotNull(item("a"))
        assertEquals(2, gallery.published.size)
    }

    @Test
    fun filesLeftBehindByTheRemovalAreReported() {
        seed("a")
        deletion.files.failing = setOf("ta")
        assertEquals(
            ExportRemoval.Done(1, 0, filesPending = true),
            export("a", removeAfter = true).removal,
        )
        assertEquals(1, deletion.pendingRequests)
    }

    @Test
    fun theRemovalCannotBeCancelled() {
        seed("a")
        var cancellable: Boolean? = null
        repository.onWrite = {
            cancellable = (exporter.state.value as? ExportState.Running)?.cancellable
            exporter.cancel()
        }
        val report = export("a", removeAfter = true)
        assertEquals(false, cancellable)
        assertNull(report.stop)
        assertEquals(ExportRemoval.Done(1, 0, filesPending = false), report.removal)
    }

    @Test
    fun aLockDuringTheRemovalStillReportsItsOutcomeWithoutIds() {
        seed("a")
        repository.onWrite = { session.lock() }
        val report = export("a", removeAfter = true)
        assertNull(report.stop)
        assertEquals(ExportRemoval.Done(1, 0, filesPending = false), report.removal)
        assertTrue(report.exportedIds.isEmpty())
        assertTrue(report.removedIds.isEmpty())
    }

    @Test
    fun leftoversAreDeletedBeforeTheFirstItemAndWithoutAnUnlock() {
        seed("a")
        session.lock()
        val release = CountDownLatch(1)
        val reached = CountDownLatch(1)
        gallery.onLeftovers = {
            reached.countDown()
            check(release.await(20, TimeUnit.SECONDS))
        }
        exporter = exporter()
        assertTrue(reached.await(20, TimeUnit.SECONDS))
        unlock()
        synchronized(events) { events.clear() }
        start("a")
        Thread.sleep(100)
        assertTrue(recorded().isEmpty())
        release.countDown()
        assertEquals(1, await().exported)
    }

    @Test
    fun aUsedUpNameStartsANewSeries() {
        seed("a")
        gallery.takenNames += setOf("IMG_20240309_150405.jpg", "IMG_20240309_150405_2.jpg")
        assertEquals(1, export("a").exported)
        assertEquals("IMG_20240309_150405_3.jpg", gallery.published.single().name)
    }

    @Test
    fun aTypeWithoutAnExtensionIsUnsupported() {
        seed("a")
        repository.put(checkNotNull(item("a")).copy(mimeType = "image/x-foo"))
        assertEquals(mapOf(ExportFailure.UNSUPPORTED_TYPE to 1), export("a").failures)
        assertFalse("insert" in recorded())
    }

    @Test
    fun refusesAnEmptySelectionALockedVaultAnOldTokenAndASecondExport() {
        seed("a")
        val token = checkNotNull(exporter.sessionToken())
        assertFalse(exporter.start(emptySet(), false, token))
        session.lock()
        assertNull(exporter.sessionToken())
        assertFalse(exporter.start(setOf("a"), false, token))
        unlock()
        assertFalse(exporter.start(setOf("a"), false, token))
        assertEquals(ExportState.Idle, exporter.state.value)

        var second: Boolean? = null
        gallery.onBlock = { _, _ -> second = exporter.start(setOf("a"), false, checkNotNull(exporter.sessionToken())) }
        assertEquals(1, export("a").exported)
        assertEquals(false, second)
        assertEquals(1, gallery.items.size)
    }

    @Test
    fun textFormsShowNoIdsNamesOrReferences() {
        seed("secret-id")
        val report = export("secret-id")
        val texts =
            listOf(
                report.toString(),
                exporter.state.value.toString(),
                SharedCopy("content://secret").toString(),
                ContentHash(ByteArray(32)).toString(),
            )
        assertTrue(texts.none { "secret" in it })
        assertEquals("ContentHash", texts.last())
    }

    private companion object {
        /** More than one 64 KiB block, so hooks run in the middle of an item. */
        const val SIZE = 200_000
        val DATE: Instant = Instant.parse("2024-03-09T15:04:05Z")
    }
}
