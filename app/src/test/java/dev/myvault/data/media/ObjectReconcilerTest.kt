package dev.myvault.data.media

import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.database.dao.MediaObjectRow
import dev.myvault.core.storage.ActiveObjectNames
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.core.storage.relativeFiles
import dev.myvault.domain.model.MediaStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ObjectReconcilerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var layout: VaultStorageLayout
    private val active = ActiveObjectNames()
    private val names = ObjectNameGenerator()
    private val references = FakeReferences()

    class FakeReferences : ObjectReferences {
        val rows = sortedMapOf<String, MediaObjectRow>()
        val nameBatches = mutableListOf<Int>()
        val rowPages = mutableListOf<Int>()
        var failReferencedAt = -1
        var failMark = false
        var onReferenced: () -> Unit = {}

        fun add(
            objectName: String,
            thumbnailName: String? = null,
            status: MediaStatus = MediaStatus.READY,
        ): String {
            val id = "%08d".format(rows.size)
            rows[id] = MediaObjectRow(id, objectName, thumbnailName, status)
            return id
        }

        override suspend fun referencedNames(
            kind: ObjectKind,
            names: List<String>,
        ): Set<String> {
            nameBatches += names.size
            if (nameBatches.size - 1 == failReferencedAt) throw IllegalStateException("database closed")
            onReferenced()
            val column =
                rows.values.mapNotNull { if (kind == ObjectKind.CONTENT) it.objectName else it.thumbnailName }.toSet()
            return names.filter { it in column }.toSet()
        }

        override suspend fun rowsAfter(
            afterId: String,
            limit: Int,
        ): List<MediaObjectRow> =
            rows
                .tailMap(afterId + "\u0000")
                .values
                .take(limit)
                .also { rowPages += it.size }

        override suspend fun markError(ids: List<String>) {
            if (failMark) throw IllegalStateException("database closed")
            ids.forEach { id -> rows[id] = rows.getValue(id).copy(status = MediaStatus.ERROR) }
        }

        override suspend fun hasItems(): Boolean = rows.isNotEmpty()
    }

    @Before
    fun setUp() {
        layout = VaultStorageLayout(folder.newFolder("vault"))
        layout.ensureDirectories()
    }

    private fun reconciler() = ObjectReconciler(layout, references, active, Dispatchers.IO) {}

    private fun file(
        directory: File,
        name: String,
    ) = File(directory, name).apply { writeBytes(byteArrayOf(1, 2, 3)) }

    private fun content(name: String = names.next()) = file(layout.objectsDirectory, name).name

    private fun thumb(name: String = names.next()) = file(layout.thumbnailsDirectory, name).name

    @Test
    fun removesTemporariesInvalidNamesAndOrphansAndMarksMissingContent() {
        val keptObject = content()
        val keptThumb = thumb()
        references.add(keptObject, keptThumb)
        val orphanObject = content()
        val orphanThumb = thumb()
        val leftoverTemporary = file(layout.temporaryDirectory, names.next()).name
        val writingTemporary = file(layout.temporaryDirectory, names.next()).name
        active.acquire(writingTemporary)
        file(layout.temporaryDirectory, "partial.tmp")
        file(layout.objectsDirectory, "photo.jpg")
        file(layout.objectsDirectory, names.next().uppercase())
        File(layout.thumbnailsDirectory, names.next()).apply { mkdir() }.also { file(it, "nested") }
        val missingId = references.add(names.next(), names.next())
        val alreadyError = references.add(names.next(), status = MediaStatus.ERROR)
        val missingThumbOnly = references.add(content(), names.next())

        val report = runBlocking { reconciler().reconcile() }

        assertEquals(
            ObjectReconciler.Report(temporariesDeleted = 2, invalidDeleted = 3, orphansDeleted = 2, markedError = 1),
            report,
        )
        assertEquals(
            listOf(
                "objects/$keptObject",
                "objects/${references.rows.getValue(missingThumbOnly).objectName}",
                "thumbs/$keptThumb",
                "tmp/$writingTemporary",
            ).sorted(),
            layout.root.relativeFiles(),
        )
        assertTrue(orphanObject !in layout.objectsDirectory.list()!!)
        assertTrue(orphanThumb !in layout.thumbnailsDirectory.list()!!)
        assertTrue(leftoverTemporary !in layout.temporaryDirectory.list()!!)
        assertEquals(MediaStatus.ERROR, references.rows.getValue(missingId).status)
        assertEquals(MediaStatus.ERROR, references.rows.getValue(alreadyError).status)
        // A missing thumbnail is M8's concern.
        assertEquals(MediaStatus.READY, references.rows.getValue(missingThumbOnly).status)
    }

    @Test
    fun databaseErrorWhileCheckingReferencesDeletesNothing() {
        repeat(600) { content() }
        file(layout.temporaryDirectory, names.next())
        file(layout.objectsDirectory, "invalid")
        val before = layout.root.relativeFiles()
        references.failReferencedAt = 1
        val failure = runCatching { runBlocking { reconciler().reconcile() } }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(before, layout.root.relativeFiles())
    }

    @Test
    fun databaseErrorWhileMarkingDeletesNothing() {
        content()
        references.add(names.next())
        val before = layout.root.relativeFiles()
        references.failMark = true
        assertTrue(runCatching { runBlocking { reconciler().reconcile() } }.isFailure)
        assertEquals(before, layout.root.relativeFiles())
    }

    @Test
    fun cancellationBeforeDeletionDeletesNothing() {
        content()
        val before = layout.root.relativeFiles()
        references.onReferenced = { throw CancellationException("locked") }
        assertTrue(runCatching { runBlocking { reconciler().reconcile() } }.exceptionOrNull() is CancellationException)
        assertEquals(before, layout.root.relativeFiles())
    }

    @Test
    fun queriesAndScansInBatchesOf500() {
        repeat(1201) { references.add(content()) }
        val report = runBlocking { reconciler().reconcile() }
        assertEquals(ObjectReconciler.Report(0, 0, 0, 0), report)
        assertEquals(listOf(500, 500, 201), references.nameBatches)
        assertEquals(listOf(500, 500, 201), references.rowPages)
        assertEquals(1201, layout.objectsDirectory.list()!!.size)
    }

    @Test
    fun writeFinishingDuringTheScanIsKept() {
        // Renamed into objects/ and still active when the scan starts; its row commits mid-scan.
        val finishing = content()
        active.acquire(finishing)
        // Acquired after the scan started, with its file already renamed (as seen by the listing).
        val started = content()
        references.onReferenced = {
            active.release(finishing)
            active.acquire(started)
            active.release(started)
        }
        val report = runBlocking { reconciler().reconcile() }
        assertEquals(0, report.orphansDeleted)
        assertEquals(setOf(finishing, started), layout.objectsDirectory.list()!!.toSet())

        // A later pass, with no write in progress, removes them as orphans.
        references.onReferenced = {}
        references.add(content())
        assertEquals(2, runBlocking { reconciler().reconcile() }.orphansDeleted)
    }

    @Test
    fun linksAreRemovedWithoutTouchingTheirTarget() {
        val outside = folder.newFolder("outside")
        val target = File(outside, "keep").apply { writeText("keep") }
        Files.createSymbolicLink(File(layout.objectsDirectory, names.next()).toPath(), target.toPath())
        Files.createSymbolicLink(File(layout.objectsDirectory, "dir-link").toPath(), outside.toPath())
        val report = runBlocking { reconciler().reconcile() }
        assertEquals(2, report.invalidDeleted)
        assertEquals(emptyList<String>(), layout.objectsDirectory.list()!!.toList())
        assertEquals("keep", target.readText())
    }

    @Test
    fun emptyTableKeepsValidObjectsButStillCleansTemporariesAndInvalidNames() {
        val objects = List(3) { content() }
        val thumbnail = thumb()
        file(layout.temporaryDirectory, names.next())
        file(layout.objectsDirectory, "photo.jpg")

        val report = runBlocking { reconciler().reconcile() }

        assertEquals(
            ObjectReconciler.Report(
                temporariesDeleted = 1,
                invalidDeleted = 1,
                orphansDeleted = 0,
                markedError = 0,
                orphansRetained = 4,
            ),
            report,
        )
        assertEquals(objects.toSet(), layout.objectsDirectory.list()!!.toSet())
        assertEquals(listOf(thumbnail), layout.thumbnailsDirectory.list()!!.toList())
        assertEquals(emptyList<String>(), layout.temporaryDirectory.list()!!.toList())

        // The first item lifts the safeguard: the others are orphans again.
        references.add(objects.first())
        val next = runBlocking { reconciler().reconcile() }
        assertEquals(3, next.orphansDeleted)
        assertEquals(listOf(objects.first()), layout.objectsDirectory.list()!!.toList())
    }

    @Test
    fun missingDirectoriesAreEmpty() {
        layout.root.deleteRecursively()
        assertEquals(ObjectReconciler.Report(0, 0, 0, 0), runBlocking { reconciler().reconcile() })
    }
}
