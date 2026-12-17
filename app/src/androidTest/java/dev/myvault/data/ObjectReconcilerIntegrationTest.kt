package dev.myvault.data

import androidx.room3.withWriteTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.crypto.ContentKeyset
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.database.TestDatabases
import dev.myvault.core.database.VaultDatabaseHandle
import dev.myvault.core.storage.ActiveObjectNames
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.data.media.ObjectReconciler
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.data.media.RoomObjectReferences
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.NewMediaItem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Orphan maintenance (ADR 0010, D3) against the real SQLCipher database and
 * the app's file system, including the leftover of an interrupted write.
 */
@RunWith(AndroidJUnit4::class)
class ObjectReconcilerIntegrationTest {
    private val databases = TestDatabases()
    private lateinit var handle: VaultDatabaseHandle
    private lateinit var media: RoomMediaRepository
    private val layout =
        VaultStorageLayout(File(databases.context.noBackupFilesDir, "test-storage-${UUID.randomUUID()}"))
    private val active = ActiveObjectNames()
    private val names = ObjectNameGenerator()
    private val cipher = VaultObjectCipher(ContentKeyset.generate())

    @Before
    fun setUp() {
        handle = databases.open()
        media = RoomMediaRepository(handle.database)
        layout.ensureDirectories()
    }

    @After
    fun tearDown() {
        databases.cleanUp()
        layout.root.deleteRecursively()
    }

    private fun reconciler() = ObjectReconciler(layout, RoomObjectReferences(handle.database), active)

    private fun addItem(withThumbnail: Boolean = true): MediaItem = runBlocking { add(withThumbnail) }

    private suspend fun add(withThumbnail: Boolean): MediaItem =
        media.add(
            NewMediaItem(
                folderId = null,
                mimeType = "image/jpeg",
                kind = MediaKind.IMAGE,
                fileSize = 3,
                originalDate = null,
                durationMs = null,
                width = null,
                height = null,
                encryptionVersion = 1,
                objectName = ObjectNameGenerator().next(),
                thumbnailName = if (withThumbnail) ObjectNameGenerator().next() else null,
                contentSha256 = null,
            ),
        )

    private fun touch(
        kind: ObjectKind,
        name: String,
    ) = layout.objectFile(kind, name).writeBytes(byteArrayOf(1, 2, 3))

    /** Leftover of a write killed mid-way: part of a real ciphertext, never closed. */
    private fun interruptedWrite(): File {
        val name = names.next()
        val temporary = layout.temporaryFile(name)
        val file = FileOutputStream(temporary)
        val encrypting = cipher.newEncryptingStream(file, ObjectKind.CONTENT, name)
        encrypting.write(ByteArray(200 * 1024) { 7 })
        file.fd.sync()
        file.close()
        return temporary
    }

    @Test
    fun interruptedWriteLeavesNoValidItemAndIsCleaned() {
        val temporary = interruptedWrite()
        assertTrue(temporary.length() > 0)
        assertEquals(emptyList<String>(), layout.objectsDirectory.list()!!.toList())
        // The partial ciphertext never authenticates, so it could not pass for an object.
        val failure =
            runCatching {
                cipher
                    .newDecryptingStream(
                        temporary.inputStream(),
                        ObjectKind.CONTENT,
                        temporary.name,
                    ).use { it.readBytes() }
            }.exceptionOrNull()
        assertTrue("got $failure", failure is VaultCryptoException)

        val report = runBlocking { reconciler().reconcile() }
        assertEquals(1, report.temporariesDeleted)
        assertEquals(emptyList<String>(), layout.temporaryDirectory.list()!!.toList())
    }

    @Test
    fun reconcilesAgainstTheRealDatabase() {
        val complete = addItem()
        touch(ObjectKind.CONTENT, complete.objectName)
        touch(ObjectKind.THUMBNAIL, complete.thumbnailName!!)
        val missingContent = addItem()
        val missingThumbnail = addItem()
        touch(ObjectKind.CONTENT, missingThumbnail.objectName)
        val orphanContent = names.next().also { touch(ObjectKind.CONTENT, it) }
        val orphanThumbnail = names.next().also { touch(ObjectKind.THUMBNAIL, it) }
        val writing = names.next().also { active.acquire(it) }
        layout.temporaryFile(writing).writeBytes(byteArrayOf(1))
        interruptedWrite()
        File(layout.objectsDirectory, "leftover.tmp").writeBytes(byteArrayOf(1))

        val report = runBlocking { reconciler().reconcile() }

        assertEquals(
            ObjectReconciler.Report(temporariesDeleted = 1, invalidDeleted = 1, orphansDeleted = 2, markedError = 1),
            report,
        )
        assertEquals(
            setOf(complete.objectName, missingThumbnail.objectName),
            layout.objectsDirectory.list()!!.toSet(),
        )
        assertEquals(setOf(complete.thumbnailName), layout.thumbnailsDirectory.list()!!.toSet())
        assertEquals(listOf(writing), layout.temporaryDirectory.list()!!.toList())
        assertTrue(orphanContent !in layout.objectsDirectory.list()!!)
        assertTrue(orphanThumbnail !in layout.thumbnailsDirectory.list()!!)
        runBlocking {
            assertEquals(MediaStatus.READY, media.get(complete.id)!!.status)
            assertEquals(MediaStatus.ERROR, media.get(missingContent.id)!!.status)
            assertEquals(MediaStatus.READY, media.get(missingThumbnail.id)!!.status)
        }
    }

    @Test
    fun batchesAboveTheQueryLimitKeepEveryReferencedObject() {
        // One transaction: 1100 separate commits would take tens of seconds on the device.
        val items =
            runBlocking { handle.database.withWriteTransaction { (1..1100).map { add(withThumbnail = false) } } }
        items.forEach { touch(ObjectKind.CONTENT, it.objectName) }
        repeat(30) { touch(ObjectKind.CONTENT, names.next()) }
        val report = runBlocking { reconciler().reconcile() }
        assertEquals(30, report.orphansDeleted)
        assertEquals(0, report.markedError)
        assertEquals(items.map { it.objectName }.toSet(), layout.objectsDirectory.list()!!.toSet())
    }

    @Test
    fun emptyDatabaseKeepsObjects() {
        val objects = List(2) { names.next().also { touch(ObjectKind.CONTENT, it) } }
        interruptedWrite()
        val report = runBlocking { reconciler().reconcile() }
        assertEquals(0, report.orphansDeleted)
        assertEquals(2, report.orphansRetained)
        assertEquals(1, report.temporariesDeleted)
        assertEquals(objects.toSet(), layout.objectsDirectory.list()!!.toSet())
    }

    @Test
    fun closedDatabaseAbortsWithoutDeleting() {
        repeat(3) { touch(ObjectKind.CONTENT, names.next()) }
        interruptedWrite()
        val before =
            layout.root
                .walkTopDown()
                .filter { it.isFile }
                .map { it.path }
                .toSet()
        handle.close()
        assertTrue(runCatching { runBlocking { reconciler().reconcile() } }.isFailure)
        assertEquals(
            before,
            layout.root
                .walkTopDown()
                .filter { it.isFile }
                .map { it.path }
                .toSet(),
        )
    }
}
