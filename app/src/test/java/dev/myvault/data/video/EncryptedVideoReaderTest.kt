package dev.myvault.data.video

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import dev.myvault.core.crypto.ContentKeyset
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.core.storage.StorageException
import dev.myvault.data.thumbnail.ThumbnailFixture
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.SeekableByteChannel
import kotlin.random.Random

/** Real Tink objects with the production 64 KiB segments, read through the player's source. */
class EncryptedVideoReaderTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var fixture: ThumbnailFixture
    private lateinit var content: ByteArray
    private lateinit var objectName: String
    private val opened = mutableListOf<SeekableByteChannel>()

    @Before fun setUp() {
        fixture = ThumbnailFixture(folder.newFolder(), ContentKeyset.DEFAULT_SEGMENT_SIZE_BYTES)
        fixture.unlock()
        // Five segments and a partial one: offsets below cross segment boundaries.
        content = Random(7).nextBytes(5 * SEGMENT + 12_345)
        objectName = fixture.write(ObjectKind.CONTENT, content)
    }

    @After fun tearDown() = fixture.close()

    private fun factory(generation: Long = fixture.session.currentGeneration()) =
        VaultDataSource.Factory(fixture.session, fixture.store, objectName, generation)

    /** A reader over the real store that records every channel it opens. */
    private fun countingReader(isOpen: () -> Boolean = { true }) =
        EncryptedVideoReader(
            openChannel = {
                fixture.store
                    .openSeekableChannel(ObjectKind.CONTENT, objectName, fixture.cipher)
                    .also { opened += it }
            },
            isOpen = isOpen,
        )

    private fun EncryptedVideoReader.readAll(chunk: Int = 7_000): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(chunk)
        while (true) {
            val count = read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) break
            assertTrue(count > 0)
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun objectFile(): File = File(fixture.layout.objectsDirectory, objectName)

    @Test fun opensAtAPositionAndReportsThePlaintextSize() {
        val reader = factory().createReader()
        assertEquals(content.size.toLong(), reader.open(0, C.LENGTH_UNSET.toLong()))
        assertArrayEquals(content, reader.readAll())
        val position = 100_000L
        assertEquals(content.size - position, reader.open(position, C.LENGTH_UNSET.toLong()))
        assertArrayEquals(content.copyOfRange(position.toInt(), content.size), reader.readAll())
        reader.close()
    }

    @Test fun boundedReadsCrossSegmentBoundaries() {
        val reader = factory().createReader()
        // Plaintext segment ends: 64 KiB minus the 16-byte tag, and the 40-byte header for the first.
        val boundaries = listOf(SEGMENT - 56L, 2L * SEGMENT - 72, 3L * SEGMENT - 88)
        for (boundary in boundaries) {
            val start = boundary - 30
            assertEquals(70L, reader.open(start, 70))
            val bytes = reader.readAll(chunk = 9)
            assertArrayEquals(content.copyOfRange(start.toInt(), start.toInt() + 70), bytes)
        }
        // A read spanning several whole segments.
        assertEquals(3L * SEGMENT, reader.open(1_000, 3L * SEGMENT))
        assertArrayEquals(content.copyOfRange(1_000, 1_000 + 3 * SEGMENT), reader.readAll(chunk = 65_536))
        reader.close()
    }

    @Test fun everyOpenSeeksWithANewChannelAndClosesThePrevious() {
        val reader = countingReader()
        val random = Random(11)
        repeat(25) {
            val position = random.nextLong(content.size.toLong())
            val length = minOf(4_096L, content.size - position)
            assertEquals(length, reader.open(position, length))
            assertArrayEquals(
                content.copyOfRange(position.toInt(), (position + length).toInt()),
                reader.readAll(chunk = 1_000),
            )
        }
        assertEquals(25, opened.size)
        assertTrue(opened.dropLast(1).none { it.isOpen })
        reader.close()
        assertFalse(opened.last().isOpen)
    }

    @Test fun lengthPastTheEndIsClampedToTheObject() {
        val reader = factory().createReader()
        val position = content.size - 10L
        assertEquals(10L, reader.open(position, 1_000))
        assertArrayEquals(content.copyOfRange(position.toInt(), content.size), reader.readAll())
        reader.close()
    }

    @Test fun positionAtTheEndReadsNothing() {
        val reader = factory().createReader()
        assertEquals(0L, reader.open(content.size.toLong(), C.LENGTH_UNSET.toLong()))
        assertEquals(C.RESULT_END_OF_INPUT, reader.read(ByteArray(16), 0, 16))
        assertEquals(0, reader.read(ByteArray(16), 0, 0))
        reader.close()
    }

    @Test fun positionPastTheEndIsOutOfRangeAndClosesTheChannel() {
        val reader = countingReader()
        try {
            reader.open(content.size + 1L, C.LENGTH_UNSET.toLong())
            fail("expected out of range")
        } catch (e: DataSourceException) {
            assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, e.reason)
            assertTrue(DataSourceException.isCausedByPositionOutOfRange(e))
        }
        assertFalse(opened.single().isOpen)
        assertFalse(reader.isChannelOpen)
    }

    @Test fun corruptedSegmentFailsAuthenticationOnlyWhereItIsRead() {
        // Ciphertext segment 2 starts after the 9-byte envelope and two 64 KiB segments.
        RandomAccessFile(objectFile(), "rw").use { file ->
            val offset = 9L + 2 * SEGMENT + 1_000
            file.seek(offset)
            val original = file.read()
            file.seek(offset)
            file.write(original xor 0x40)
        }
        val reader = factory().createReader()
        // Segment 0 (the size probe) and segment 1 still authenticate.
        assertEquals(1_000L, reader.open(70_000, 1_000))
        assertArrayEquals(content.copyOfRange(70_000, 71_000), reader.readAll())
        // Plaintext segment 2 is [131000, 196520).
        reader.open(150_000, 1_000)
        try {
            reader.readAll()
            fail("expected authentication failure")
        } catch (_: VaultCryptoException.AuthenticationFailed) {
            // Never reported as end of input.
        }
        // A later segment is still readable through a new channel.
        assertEquals(1_000L, reader.open(200_000, 1_000))
        assertArrayEquals(content.copyOfRange(200_000, 201_000), reader.readAll())
        reader.close()
    }

    @Test fun lockedSessionNeverOpensAChannel() {
        val reader = factory().createReader()
        fixture.session.lock()
        try {
            reader.open(0, C.LENGTH_UNSET.toLong())
            fail("expected closed session")
        } catch (_: VideoSessionClosedException) {
            // Checked before any file is touched.
        }
        assertFalse(reader.isChannelOpen)
    }

    @Test fun lockBetweenReadsClosesTheChannel() {
        val factory = factory()
        val reader = factory.createReader()
        reader.open(0, C.LENGTH_UNSET.toLong())
        assertTrue(reader.read(ByteArray(1_000), 0, 1_000) > 0)
        fixture.session.lock()
        try {
            reader.read(ByteArray(1_000), 0, 1_000)
            fail("expected closed session")
        } catch (_: VideoSessionClosedException) {
            // Every read checks the session.
        }
        assertFalse(reader.isChannelOpen)
    }

    @Test fun aNewUnlockDoesNotReviveAnOlderGeneration() {
        val reader = factory().createReader()
        fixture.session.lock()
        fixture.unlock()
        assertTrue(fixture.session.isUnlocked.value)
        try {
            reader.open(0, C.LENGTH_UNSET.toLong())
            fail("expected closed session")
        } catch (_: VideoSessionClosedException) {
            // Bound to the generation captured with the player.
        }
        assertEquals(content.size.toLong(), factory().createReader().open(0, C.LENGTH_UNSET.toLong()))
    }

    @Test fun closeReleasesTheChannelIsIdempotentAndLaterReadsFail() {
        val reader = countingReader()
        reader.open(0, C.LENGTH_UNSET.toLong())
        reader.close()
        reader.close()
        assertFalse(opened.single().isOpen)
        try {
            reader.read(ByteArray(10), 0, 10)
            fail("expected a closed source")
        } catch (e: IOException) {
            assertFalse(e is VaultCryptoException)
        }
        // Media3 may reopen the same source for the next request.
        assertEquals(10L, reader.open(5, 10))
        assertArrayEquals(content.copyOfRange(5, 15), reader.readAll())
        assertEquals(2, opened.size)
        reader.close()
    }

    @Test fun cancellingFromAnotherThreadStopsTheReader() {
        val reader = countingReader()
        reader.open(0, C.LENGTH_UNSET.toLong())
        assertTrue(reader.read(ByteArray(100), 0, 100) > 0)
        // The loader's cancellation ends with close(); a read racing it must not continue.
        val closer = Thread { reader.close() }.apply { start() }
        closer.join(5_000)
        assertFalse(opened.single().isOpen)
        try {
            reader.read(ByteArray(100), 0, 100)
            fail("expected a closed source")
        } catch (_: IOException) {
            // Closed channel.
        }
    }

    @Test fun missingObjectIsReportedAsSuch() {
        assertTrue(objectFile().delete())
        try {
            factory().createReader().open(0, C.LENGTH_UNSET.toLong())
            fail("expected missing object")
        } catch (_: StorageException.ObjectMissing) {
            // Never retried by the load error policy.
        }
    }

    @Test fun nothingIsWrittenToDisk() =
        runBlocking {
            val before =
                fixture.layout.root
                    .walk()
                    .map { it.relativeTo(fixture.layout.root).path }
                    .toSet()
            val reader = factory().createReader()
            reader.open(0, C.LENGTH_UNSET.toLong())
            reader.readAll()
            reader.close()
            val after =
                fixture.layout.root
                    .walk()
                    .map { it.relativeTo(fixture.layout.root).path }
                    .toSet()
            assertEquals(before, after)
        }

    private companion object {
        const val SEGMENT = ContentKeyset.DEFAULT_SEGMENT_SIZE_BYTES
    }
}
