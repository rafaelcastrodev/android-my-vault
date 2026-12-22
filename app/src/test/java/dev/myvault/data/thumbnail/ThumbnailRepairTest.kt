package dev.myvault.data.thumbnail

import dev.myvault.core.crypto.ObjectKind
import dev.myvault.domain.model.MediaKind
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.atomic.AtomicInteger

/** ADR 0013, D6 with the real store and cipher and the in-memory catalog. */
class ThumbnailRepairTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var fixture: ThumbnailFixture
    private lateinit var repair: ThumbnailRepair<*>
    private val renders = AtomicInteger()
    private var render: (SeekableByteChannel, MediaKind) -> ByteArray? = { _, _ -> REBUILT.copyOf() }

    @Before
    fun setUp() {
        fixture = ThumbnailFixture(folder.newFolder("vault"))
        repair =
            ThumbnailRepair(
                session = fixture.session,
                mediaOf = { it.data.media },
                store = fixture.store,
                renderer = { plaintext, kind ->
                    renders.incrementAndGet()
                    render(plaintext, kind)
                },
            )
        fixture.unlock()
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    private fun repair(
        itemId: String,
        failedName: String?,
    ): String? = runBlocking { repair.repair(itemId, failedName) }

    @Test
    fun brokenThumbnailIsReplacedAndTheOldFileDeleted() {
        val old = fixture.write(ObjectKind.THUMBNAIL, byteArrayOf(1, 2, 3))
        val item = fixture.addItem(CONTENT, old)
        var seen: ByteArray? = null
        render = { plaintext, _ ->
            seen = ByteArray(plaintext.size().toInt()).also { plaintext.read(java.nio.ByteBuffer.wrap(it)) }
            REBUILT.copyOf()
        }

        val rebuilt = checkNotNull(repair(item, old))

        assertArrayEquals("rendered from the decrypted content", CONTENT, seen)
        assertNotEquals(old, rebuilt)
        assertEquals(rebuilt, fixture.thumbnailOf(item))
        assertArrayEquals(REBUILT, fixture.read(ObjectKind.THUMBNAIL, rebuilt))
        assertEquals(setOf(rebuilt), fixture.thumbnailFiles())
        assertFalse(repair.hasFailed(item))
    }

    @Test
    fun itemWithoutThumbnailGetsOne() {
        val item = fixture.addItem(CONTENT, null, MediaKind.VIDEO)
        val rebuilt = checkNotNull(repair(item, null))
        assertEquals(rebuilt, fixture.thumbnailOf(item))
        assertEquals(setOf(rebuilt), fixture.thumbnailFiles())
    }

    @Test
    fun staleNameGetsTheCurrentThumbnailWithoutRendering() {
        val current = fixture.write(ObjectKind.THUMBNAIL, REBUILT)
        val item = fixture.addItem(CONTENT, current)
        assertEquals(current, repair(item, "0".repeat(32)))
        assertEquals(0, renders.get())
    }

    @Test
    fun failuresAreRememberedForTheProcess() {
        val item = fixture.addItem(CONTENT, null)
        render = { _, _ -> null }
        assertNull(repair(item, null))
        assertNull(repair(item, null))
        assertEquals("not retried", 1, renders.get())
        assertTrue(repair.hasFailed(item))
        assertEquals(emptySet<String>(), fixture.thumbnailFiles())
    }

    @Test
    fun missingOrCorruptedContentIsRememberedWithoutRendering() {
        val missing = fixture.addItem(CONTENT, null)
        fixture.layout
            .objectFile(
                ObjectKind.CONTENT,
                fixture.data.media.items
                    .getValue(missing)
                    .objectName,
            ).delete()
        assertNull(repair(missing, null))
        assertTrue(repair.hasFailed(missing))

        val corrupted = fixture.addItem(CONTENT, null)
        fixture.layout
            .objectFile(
                ObjectKind.CONTENT,
                fixture.data.media.items
                    .getValue(corrupted)
                    .objectName,
            ).writeBytes(ByteArray(64))
        assertNull(repair(corrupted, null))
        assertTrue(repair.hasFailed(corrupted))
        assertEquals(0, renders.get())
    }

    @Test
    fun oversizedRenderIsRejectedAndRemembered() {
        val item = fixture.addItem(CONTENT, null)
        render = { _, _ -> ByteArray(ThumbnailLoader.MAX_THUMBNAIL_BYTES + 1) }
        assertNull(repair(item, null))
        assertTrue(repair.hasFailed(item))
        assertEquals(emptySet<String>(), fixture.thumbnailFiles())
    }

    @Test
    fun oneRepairAtATimeAndOnePerItem() {
        val items = List(4) { fixture.addItem(CONTENT + it.toByte(), null) }
        val running = AtomicInteger()
        val peak = AtomicInteger()
        render = { _, _ ->
            peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            Thread.sleep(30)
            running.decrementAndGet()
            REBUILT.copyOf()
        }

        val names =
            runBlocking {
                (items + items + items).map { id -> async { id to repair.repair(id, null) } }.awaitAll()
            }

        assertEquals("never two renders at once", 1, peak.get())
        assertEquals("one render per item", items.size, renders.get())
        names.groupBy({ it.first }, { it.second }).forEach { (id, results) ->
            assertEquals(setOf(fixture.thumbnailOf(id)), results.toSet())
        }
        assertEquals(items.size, fixture.thumbnailFiles().size)
    }

    @Test
    fun itemDeletedMeanwhileDeletesTheNewObject() {
        val item = fixture.addItem(CONTENT, null)
        render = { _, _ ->
            fixture.data.media.items
                .remove(item)
            REBUILT.copyOf()
        }
        assertNull(repair(item, null))
        assertEquals(emptySet<String>(), fixture.thumbnailFiles())
    }

    @Test
    fun rowChangedMeanwhileKeepsTheOtherWriterAndDeletesTheNewObject() {
        val other = fixture.write(ObjectKind.THUMBNAIL, byteArrayOf(9))
        val item = fixture.addItem(CONTENT, null)
        render = { _, _ ->
            val items = fixture.data.media.items
            items[item] = items.getValue(item).copy(thumbnailName = other)
            REBUILT.copyOf()
        }
        assertEquals(other, repair(item, null))
        assertEquals(other, fixture.thumbnailOf(item))
        assertEquals(setOf(other), fixture.thumbnailFiles())
    }

    @Test
    fun lockedDoesNothingAndIsNotRemembered() {
        val item = fixture.addItem(CONTENT, null)
        fixture.session.lock()
        assertNull(repair(item, null))
        assertFalse(repair.hasFailed(item))
        assertEquals(0, renders.get())
    }

    @Test
    fun lockDuringTheRepairDiscardsTheNewObject() {
        val item = fixture.addItem(CONTENT, null)
        render = { _, _ ->
            fixture.session.lock()
            REBUILT.copyOf()
        }
        assertNull(repair(item, null))
        assertNull(fixture.thumbnailOf(item))
        assertEquals(emptySet<String>(), fixture.thumbnailFiles())
        assertFalse(repair.hasFailed(item))
    }

    @Test
    fun transientStorageErrorIsNotRemembered() {
        val item = fixture.addItem(CONTENT, null)
        val objectFile =
            fixture.layout.objectFile(
                ObjectKind.CONTENT,
                fixture.data.media.items
                    .getValue(item)
                    .objectName,
            )
        // A directory at the object path produces a storage read error on Windows and POSIX.
        check(objectFile.delete())
        check(objectFile.mkdir())
        val error = runCatching { repair(item, null) }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error is IOException)
        assertFalse(repair.hasFailed(item))
    }

    private companion object {
        val CONTENT = ByteArray(20_000) { (it * 7).toByte() }
        val REBUILT = "RIFF....WEBPrebuilt".toByteArray()
    }
}
