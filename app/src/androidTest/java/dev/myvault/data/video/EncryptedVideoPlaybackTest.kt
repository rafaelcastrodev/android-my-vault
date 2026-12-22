package dev.myvault.data.video

import android.os.Debug
import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.VideoFixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * The real player stack (ExoPlayer, [VaultDataSource], Tink channel) over
 * MP4 files encoded on the device and encrypted into the test app's vault.
 */
@RunWith(AndroidJUnit4::class)
class EncryptedVideoPlaybackTest {
    @get:Rule val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var sources: File
    private val bytesRead = AtomicLong()
    private val opens = AtomicInteger()
    private val listener =
        object : TransferListener {
            override fun onTransferInitializing(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
            ) = Unit

            override fun onTransferStart(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
            ) {
                opens.incrementAndGet()
            }

            override fun onBytesTransferred(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
                bytesTransferred: Int,
            ) {
                bytesRead.addAndGet(bytesTransferred.toLong())
            }

            override fun onTransferEnd(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
            ) = Unit
        }
    private lateinit var videos: SessionVideoPlayer<*>
    private var player: Player? = null
    private val failures = mutableListOf<VideoFailure>()
    private val errors = mutableListOf<PlaybackException>()

    @Before fun setUp() {
        sources = File(context.noBackupFilesDir, "test-video-${UUID.randomUUID()}").apply { mkdirs() }
        val container = vault.container
        videos =
            SessionVideoPlayer(
                context,
                container.session,
                { RoomMediaRepository(it.database) },
                container.objectStore,
                listener,
            )
    }

    @After fun tearDown() {
        player?.let { onMain { videos.release(it) } }
        sources.deleteRecursively()
    }

    private fun <T> onMain(block: suspend () -> T): T = runBlocking(Dispatchers.Main) { block() }

    private fun open(id: String): Player =
        onMain {
            videos
                .open(VideoRef(id), vault.container.session.currentGeneration()) { failures += it }
                .also { created ->
                    player = created
                    created.addListener(
                        object : Player.Listener {
                            override fun onPlayerError(error: PlaybackException) {
                                errors += error
                            }
                        },
                    )
                }
        }

    private fun waitUntil(
        timeoutMs: Long = 20_000,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!onMain { condition() }) {
            check(System.currentTimeMillis() < deadline) { "timed out" }
            Thread.sleep(20)
        }
    }

    private fun store(video: VideoFixtures.Video): String = runBlocking { VideoFixtures.store(vault.container, video) }

    @Test fun playbackStartsWithoutReadingTheWholeFileSeeksAndPauses() {
        val video = VideoFixtures.writeNoiseMp4(File(sources, "source"), 640, 360, 24, 16_000_000)
        val id = store(video)
        val started = System.nanoTime()
        val player = open(id)
        waitUntil { player.playbackState == Player.STATE_READY && player.isPlaying }
        val readAtStart = bytesRead.get()
        Log.i(TAG, "start ms=${(System.nanoTime() - started) / 1_000_000} read=$readAtStart size=${video.size}")
        assertTrue("read $readAtStart of ${video.size}", readAtStart < video.size / 2)
        Thread.sleep(3_000)
        // The 32 MiB byte target stops loading before the end of a 48 MB file.
        assertTrue("read ${bytesRead.get()} of ${video.size}", bytesRead.get() < video.size)
        assertTrue(failures.isEmpty())

        val targets = listOf(20_000L, 2_000L, 15_500L, 500L, 11_000L, 22_000L, 7_250L, 0L, 18_000L, 4_000L)
        for (target in targets) {
            val opensBefore = opens.get()
            onMain { player.seekTo(target) }
            waitUntil { player.playbackState == Player.STATE_READY && abs(player.currentPosition - target) < 1_500 }
            assertTrue(opens.get() >= opensBefore)
        }
        assertTrue(failures.isEmpty())

        onMain { player.pause() }
        waitUntil { !player.isPlaying }
        val paused = onMain { player.currentPosition }
        Thread.sleep(700)
        assertTrue(abs(onMain { player.currentPosition } - paused) < 100)
        onMain { player.play() }
        waitUntil { player.isPlaying }
        Thread.sleep(1_000)
        assertTrue(onMain { player.currentPosition } > paused + 500)
        assertTrue(failures.isEmpty())
        assertTrue(errors.isEmpty())
    }

    @Test fun corruptedSegmentEndsInAGenericUnreadableFailureWithoutRetries() {
        val video = VideoFixtures.writeNoiseMp4(File(sources, "source"), 640, 360, 8, 4_000_000)
        val id = store(video)
        VideoFixtures.corrupt(runBlocking { VideoFixtures.objectFile(vault.container, id) }, 0.5)
        val player = open(id)
        waitUntil { failures.isNotEmpty() }
        assertEquals(listOf(VideoFailure.UNREADABLE), failures)
        val error = errors.single()
        assertTrue(
            generateSequence<Throwable>(error) { it.cause }.any { it is VaultCryptoException.AuthenticationFailed },
        )
        // No retry loop after a fatal failure.
        val opensAfterError = opens.get()
        Thread.sleep(2_000)
        assertEquals(opensAfterError, opens.get())
        assertEquals(Player.STATE_IDLE, onMain { player.playbackState })
    }

    @Test fun videoWithoutASupportedTrackIsUnsupported() {
        val video = VideoFixtures.writeNoiseMp4(File(sources, "source"), 320, 240, 3, 1_000_000)
        VideoFixtures.tamperCodec(video.file)
        val id = store(video)
        open(id)
        waitUntil { failures.isNotEmpty() }
        assertEquals(listOf(VideoFailure.UNSUPPORTED), failures)
    }

    @Test fun longVideoKeepsMemoryBounded() {
        val video = VideoFixtures.writeNoiseMp4(File(sources, "source"), 320, 240, 120, 3_000_000)
        val id = store(video)
        val runtime = Runtime.getRuntime()

        fun heap() = runtime.totalMemory() - runtime.freeMemory()
        System.gc()
        val heapBefore = heap()
        val pssBefore = Debug.getPss()
        val player = open(id)
        waitUntil { player.playbackState == Player.STATE_READY }
        var maxHeap = heapBefore
        var maxPss = pssBefore
        for (fraction in listOf(0.0, 0.25, 0.5, 0.75, 0.95)) {
            val target = (video.durationMs * fraction).toLong()
            onMain { player.seekTo(target) }
            waitUntil { player.playbackState == Player.STATE_READY && abs(player.currentPosition - target) < 1_500 }
            Thread.sleep(2_000)
            maxHeap = maxOf(maxHeap, heap())
            maxPss = maxOf(maxPss, Debug.getPss())
        }
        val buffered = onMain { player.totalBufferedDuration }
        Log.i(
            TAG,
            "long size=${video.size} read=${bytesRead.get()} heapBefore=${heapBefore shr 20}MiB " +
                "heapMax=${maxHeap shr 20}MiB pssBeforeKiB=$pssBefore pssMaxKiB=$maxPss bufferedMs=$buffered",
        )
        assertTrue(failures.isEmpty())
        // Compressed samples stay under the 32 MiB target; allow decoder and player overhead.
        assertTrue("heap grew ${(maxHeap - heapBefore) shr 20} MiB", maxHeap - heapBefore < 64L * 1024 * 1024)
        assertTrue("PSS grew ${(maxPss - pssBefore) / 1024} MiB", maxPss - pssBefore < 192L * 1024)
    }

    @Test fun playbackWritesNoFile() {
        val video = VideoFixtures.writeNoiseMp4(File(sources, "source"), 320, 240, 6, 2_000_000)
        val id = store(video)
        val roots =
            listOfNotNull(
                context.cacheDir,
                context.codeCacheDir,
                context.filesDir,
                context.noBackupFilesDir,
                context.externalCacheDir,
                context.getExternalFilesDir(null),
            )

        fun snapshot(): Set<String> =
            roots
                .flatMap { root -> root.walk().filter { it.isFile }.map { it.path } }
                .filterNot { it.startsWith(sources.path) }
                .toSet()
        val before = snapshot()
        val player = open(id)
        waitUntil { player.playbackState == Player.STATE_READY }
        onMain { player.seekTo(3_000) }
        waitUntil { player.playbackState == Player.STATE_READY }
        Thread.sleep(1_000)
        onMain { videos.release(player) }
        this.player = null
        val created = snapshot() - before
        assertTrue("new files: ${created.size}", created.isEmpty())
        assertEquals(0, videos.activePlayers)
    }

    @Test fun lockStopsReadsOfTheOpenPlayer() {
        val video = VideoFixtures.writeNoiseMp4(File(sources, "source"), 640, 360, 24, 16_000_000)
        val id = store(video)
        val player = open(id)
        waitUntil { player.playbackState == Player.STATE_READY }
        onMain { vault.container.vaultAccess.lock() }
        // Loading continues only until the next read checks the session.
        onMain { player.seekTo(20_000) }
        waitUntil { failures.isNotEmpty() || player.playbackState == Player.STATE_IDLE }
        assertFalse(failures.contains(VideoFailure.UNSUPPORTED))
        assertTrue(
            errors.all { error ->
                generateSequence<Throwable>(error) { it.cause }.any { it is VideoSessionClosedException }
            },
        )
    }

    private companion object {
        const val TAG = "VaultVideoTest"
    }
}
