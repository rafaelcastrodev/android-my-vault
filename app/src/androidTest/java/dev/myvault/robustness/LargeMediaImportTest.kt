package dev.myvault.robustness

import android.net.Uri
import android.os.StatFs
import android.util.Log
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.data.media.ImportResult
import dev.myvault.data.media.ImportState
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.data.media.StartResult
import dev.myvault.data.video.SessionVideoPlayer
import dev.myvault.data.video.VideoFailure
import dev.myvault.data.video.VideoRef
import dev.myvault.domain.model.MediaKind
import dev.myvault.testing.LargeSources
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.VideoFixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Large and long media through the whole import (ADR 0020). Opt-in
 * (`-e vaultLarge on`): a source above 2 GiB (offsets past `Int.MAX_VALUE`
 * in the copy, the Tink stream and the seekable reader) and a long video
 * generated on the device, imported and played with seeks near the end.
 * Sources live in `noBackupFilesDir/test-large` and are deleted at the end.
 * Only sizes and times go to logcat (tag `VaultLargeMedia`).
 */
@RunWith(AndroidJUnit4::class)
class LargeMediaImportTest {
    @get:Rule
    val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sources = File(context.noBackupFilesDir, "test-large")

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("vaultLarge") == "on")
        sources.deleteRecursively()
        sources.mkdirs()
    }

    @After
    fun tearDown() {
        sources.deleteRecursively()
    }

    private fun import(file: File): ImportResult {
        val importer = vault.container.importer
        assertEquals(
            StartResult.STARTED,
            importer.start(Uri.fromFile(file).toString(), checkNotNull(importer.selectionToken())),
        )
        return runBlocking {
            withTimeout(1_800_000) { importer.state.first { it is ImportState.Finished } as ImportState.Finished }
        }.result.also { importer.dismissResult() }
    }

    @Test
    fun fileLargerThanTwoGibibytesIsImportedAndReadBackAtTheEnd() {
        val size = 2L * 1024 * 1024 * 1024 + 160L * 1024 * 1024
        assumeTrue("needs room for the source and its copy", StatFs(sources.path).availableBytes > size * 3)
        val source = File(sources, "huge")
        val started = System.nanoTime()
        val sha = LargeSources.write(source, size)
        val writtenMs = (System.nanoTime() - started) / 1_000_000

        val importStarted = System.nanoTime()
        val result = import(source) as ImportResult.Imported
        val importMs = (System.nanoTime() - importStarted) / 1_000_000
        assertEquals(MediaKind.VIDEO, result.kind)

        val container = vault.container
        val item =
            runBlocking {
                checkNotNull(
                    RoomMediaRepository(checkNotNull(container.session.databaseOrNull()).database).get(result.itemId),
                )
            }
        assertEquals(size, item.fileSize)
        val cipher = checkNotNull(container.session.withKeys { it.objectCipher })
        val verifyStarted = System.nanoTime()
        val digest = runBlocking { container.objectStore.verify(ObjectKind.CONTENT, item.objectName, cipher) }
        val verifyMs = (System.nanoTime() - verifyStarted) / 1_000_000
        assertEquals(size, digest.size)
        assertArrayEquals(sha, digest.sha256)

        // Random access past 2 GiB: the last 64 KiB through the seekable channel match the source.
        val tail = 64 * 1024
        val expected = ByteArray(tail)
        RandomAccessFile(source, "r").use { raf ->
            raf.seek(size - tail)
            raf.readFully(expected)
        }
        val actual = ByteBuffer.allocate(tail)
        container.objectStore.openSeekableChannel(ObjectKind.CONTENT, item.objectName, cipher).use { channel ->
            channel.position(size - tail)
            while (actual.hasRemaining()) check(channel.read(actual) > 0)
        }
        assertArrayEquals(expected, actual.array())
        Log.i(TAG, "huge size=$size writeMs=$writtenMs importMs=$importMs verifyMs=$verifyMs")
    }

    @Test
    fun longVideoIsImportedAndPlaysWithSeeksToTheEnd() {
        val minutes = InstrumentationRegistry.getArguments().getString("vaultLargeMinutes")?.toIntOrNull() ?: 20
        val encodeStarted = System.nanoTime()
        val video = VideoFixtures.writeNoiseMp4(File(sources, "long"), 320, 240, minutes * 60, 600_000)
        val encodeMs = (System.nanoTime() - encodeStarted) / 1_000_000

        val result = import(video.file) as ImportResult.Imported
        assertEquals(MediaKind.VIDEO, result.kind)
        assertNotNull("thumbnail generated from the source", result.thumbnailName)

        val container = vault.container
        val failures = mutableListOf<VideoFailure>()
        val videos =
            SessionVideoPlayer(context, container.session, { RoomMediaRepository(it.database) }, container.objectStore)
        val player =
            runBlocking(Dispatchers.Main) {
                videos.open(VideoRef(result.itemId), container.session.currentGeneration()) { failures += it }
            }
        try {
            fun <T> onMain(block: () -> T): T = runBlocking(Dispatchers.Main) { block() }

            fun waitUntil(condition: () -> Boolean) {
                val deadline = System.currentTimeMillis() + 30_000
                while (!onMain(condition)) {
                    check(System.currentTimeMillis() < deadline) { "timed out; failures=$failures" }
                    Thread.sleep(20)
                }
            }
            waitUntil { player.playbackState == Player.STATE_READY }
            val duration = onMain { player.duration }
            assertTrue("duration $duration", abs(duration - minutes * 60_000L) < 2_000)
            for (fraction in listOf(0.5, 0.1, 0.9, 0.98, 0.3)) {
                val target = (duration * fraction).toLong()
                val seekStarted = System.nanoTime()
                onMain { player.seekTo(target) }
                waitUntil { player.playbackState == Player.STATE_READY && abs(player.currentPosition - target) < 1_500 }
                Log.i(TAG, "seek fraction=$fraction ms=${(System.nanoTime() - seekStarted) / 1_000_000}")
            }
            onMain { player.play() }
            waitUntil { player.isPlaying }
            assertTrue(failures.isEmpty())
            Log.i(TAG, "long minutes=$minutes size=${video.size} encodeMs=$encodeMs")
        } finally {
            runBlocking(Dispatchers.Main) { videos.release(player) }
        }
    }

    private companion object {
        const val TAG = "VaultLargeMedia"
    }
}
