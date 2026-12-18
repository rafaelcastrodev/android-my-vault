package dev.myvault.data.media

import android.net.Uri
import android.os.StatFs
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.database.queryLong
import dev.myvault.domain.model.MediaKind
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** `file:` sources are not MediaStore items: the deletion is never offered (ADR 0012, D1). */
private val NOT_DELETABLE = OriginalState.Settled(OriginalOutcome.UNSUPPORTED)

/**
 * A source larger than the app's heap limit is imported through the real
 * container while the Java heap is sampled: the import streams, so the heap
 * in use stays far below the file size (spec RF-03, M6 acceptance).
 * Only sizes and times go to logcat (tag `VaultImportMemory`).
 */
@RunWith(AndroidJUnit4::class)
class LargeImportMemoryTest {
    @get:Rule
    val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var sourceDirectory: File

    @Before
    fun setUp() {
        sourceDirectory = File(context.noBackupFilesDir, "test-import-${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        sourceDirectory.deleteRecursively()
    }

    private fun usedHeap(): Long = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    @Test
    fun largeFileIsStreamedWithBoundedHeap() {
        val size = 512L * 1024 * 1024
        val free = StatFs(context.noBackupFilesDir.path).availableBytes
        assumeTrue("needs room for the source and its encrypted copy", free > size * 3)
        val maxHeap = Runtime.getRuntime().maxMemory()
        assertTrue("the file must not fit in the heap", size > maxHeap)

        val source = File(sourceDirectory, "big")
        val digest = MessageDigest.getInstance("SHA-256")
        val header =
            byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + byteArrayOf(0, 0, 2, 0) + "isomavc1".toByteArray()
        source.outputStream().buffered(1024 * 1024).use { out ->
            out.write(header)
            digest.update(header)
            val random = Random(42)
            val chunk = ByteArray(1024 * 1024)
            var remaining = size - header.size
            while (remaining > 0) {
                random.nextBytes(chunk)
                val count = minOf(remaining, chunk.size.toLong()).toInt()
                out.write(chunk, 0, count)
                digest.update(chunk, 0, count)
                remaining -= count
            }
        }
        val expected = digest.digest()

        Runtime.getRuntime().gc()
        Thread.sleep(200)
        val baseline = usedHeap()
        val peak = AtomicLong(baseline)
        val sampling = AtomicBoolean(true)
        val sampler =
            Thread {
                while (sampling.get()) {
                    peak.accumulateAndGet(usedHeap(), ::maxOf)
                    Thread.sleep(20)
                }
            }.apply { start() }

        val started = System.nanoTime()
        val importer = vault.container.importer
        assertEquals(
            StartResult.STARTED,
            importer.start(Uri.fromFile(source).toString(), checkNotNull(importer.selectionToken())),
        )
        val result =
            runBlocking {
                withTimeout(600_000) { importer.state.first { it is ImportState.Finished } as ImportState.Finished }
            }.result
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        sampling.set(false)
        sampler.join()

        val growth = peak.get() - baseline
        Log.i(TAG, "size=$size maxHeap=$maxHeap baseline=$baseline peakGrowth=$growth elapsedMs=$elapsedMs")
        // Random bytes after an ftyp box: no frame can be extracted, so no thumbnail (D1).
        val imported = result as ImportResult.Imported
        assertEquals(ImportResult.Imported(imported.itemId, MediaKind.VIDEO, null, NOT_DELETABLE), result)
        assertTrue("heap growth $growth bytes", growth < MAX_HEAP_GROWTH)

        val database = checkNotNull(vault.container.session.databaseOrNull()).database
        val item = runBlocking { checkNotNull(RoomMediaRepository(database).findByContentSha256(expected)) }
        assertEquals(size, item.fileSize)
        runBlocking { assertEquals(1L, database.queryLong("SELECT COUNT(*) FROM media_items")) }
        assertArrayEquals(
            expected,
            source.inputStream().use { input ->
                val check = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check.update(buffer, 0, count)
                }
                check.digest()
            },
        )
    }

    private companion object {
        const val TAG = "VaultImportMemory"

        /** Generous bound (garbage not yet collected counts as used); still a fraction of the file. */
        const val MAX_HEAP_GROWTH = 64L * 1024 * 1024
    }
}
