package dev.myvault.data.video

import android.os.Debug
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.VideoFixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.random.Random

/**
 * D3 (ADR 0016): the player's buffer with a high-bitrate video on the device.
 * Opt-in with `-e vaultBenchmark video`; skipped in the normal suite. Logs
 * numbers only (tag [TAG]).
 *
 * Arguments: `vaultBenchmarkWidth`/`Height` (1920×1080), `vaultBenchmarkMbps`
 * (40), `vaultBenchmarkSeconds` (40), `vaultBenchmarkTargetMiB` (32, the
 * approved target; other values only for comparison).
 *
 * Measures time to the first READY, 20 s of playback sampled every 250 ms
 * (bytes held by the load control's allocator, buffered duration, Java heap,
 * PSS, stalls), and 10 seeks to random positions (time to READY).
 */
@RunWith(AndroidJUnit4::class)
class VideoBufferBenchmarkTest {
    @get:Rule val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val arguments = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.noBackupFilesDir, "bench-video-${UUID.randomUUID()}")
    private val width = arguments.getString("vaultBenchmarkWidth")?.toInt() ?: 1920
    private val height = arguments.getString("vaultBenchmarkHeight")?.toInt() ?: 1080
    private val mbps = arguments.getString("vaultBenchmarkMbps")?.toInt() ?: 40
    private val seconds = arguments.getString("vaultBenchmarkSeconds")?.toInt() ?: 40
    private val targetMiB = arguments.getString("vaultBenchmarkTargetMiB")?.toInt() ?: 32
    private var player: Player? = null
    private lateinit var videos: SessionVideoPlayer<*>

    @After fun tearDown() {
        player?.let { created -> onMain { videos.release(created) } }
        directory.deleteRecursively()
    }

    private fun <T> onMain(block: suspend () -> T): T = runBlocking(Dispatchers.Main) { block() }

    private fun waitUntil(
        timeoutMs: Long = 30_000,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!onMain { condition() }) {
            check(System.currentTimeMillis() < deadline) { "timed out" }
            Thread.sleep(10)
        }
    }

    @Test fun measureBuffer() {
        assumeTrue("benchmark runs only with -e $ARGUMENT video", arguments.getString(ARGUMENT) == "video")
        directory.mkdirs()
        val encodeStart = System.nanoTime()
        val video = VideoFixtures.writeNoiseMp4(File(directory, "source"), width, height, seconds, mbps * 1_000_000)
        val encodeMs = (System.nanoTime() - encodeStart) / 1_000_000
        val id = runBlocking { VideoFixtures.store(vault.container, video) }
        val bytesRead = AtomicLong()
        val listener =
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
                ) = Unit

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
        // Same allocator settings as DefaultLoadControl's default, kept here to read its usage.
        val allocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE)
        videos =
            SessionVideoPlayer(
                context,
                vault.container.session,
                { RoomMediaRepository(it.database) },
                vault.container.objectStore,
                listener,
                loadControl = {
                    DefaultLoadControl
                        .Builder()
                        .setAllocator(allocator)
                        .setBufferDurationsMs(
                            VideoPlaybackPolicy.MIN_BUFFER_MS,
                            VideoPlaybackPolicy.MAX_BUFFER_MS,
                            VideoPlaybackPolicy.BUFFER_FOR_PLAYBACK_MS,
                            VideoPlaybackPolicy.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                        ).setTargetBufferBytes(targetMiB * 1024 * 1024)
                        .setPrioritizeTimeOverSizeThresholds(false)
                        .build()
                },
            )
        val runtime = Runtime.getRuntime()
        System.gc()
        val heapBefore = runtime.totalMemory() - runtime.freeMemory()
        val pssBefore = Debug.getPss()
        val stalls = AtomicLong()
        val start = System.nanoTime()
        val created =
            onMain {
                videos.open(VideoRef(id), vault.container.session.currentGeneration()) { error("playback failed: $it") }
            }
        player = created
        onMain {
            created.addListener(
                object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_BUFFERING && created.playWhenReady) stalls.incrementAndGet()
                    }
                },
            )
        }
        waitUntil { created.playbackState == Player.STATE_READY }
        val startMs = (System.nanoTime() - start) / 1_000_000
        val readAtStart = bytesRead.get()
        stalls.set(0)
        var maxAllocated = 0L
        var maxBufferedMs = 0L
        var minBufferedMs = Long.MAX_VALUE
        var maxHeap = heapBefore
        var maxPss = pssBefore
        repeat(80) {
            Thread.sleep(250)
            val allocated = onMain { allocator.totalBytesAllocated.toLong() }
            val buffered = onMain { created.totalBufferedDuration }
            maxAllocated = maxOf(maxAllocated, allocated)
            maxBufferedMs = maxOf(maxBufferedMs, buffered)
            if (it >= 8) minBufferedMs = minOf(minBufferedMs, buffered)
            maxHeap = maxOf(maxHeap, runtime.totalMemory() - runtime.freeMemory())
            if (it % 8 == 0) maxPss = maxOf(maxPss, Debug.getPss())
        }
        val playStalls = stalls.get()
        val random = Random(5)
        val seekTimes =
            (0 until 10)
                .map {
                    val target = random.nextLong(video.durationMs - 3_000)
                    val began = System.nanoTime()
                    onMain { created.seekTo(target) }
                    waitUntil {
                        created.playbackState == Player.STATE_READY && abs(
                            created.currentPosition - target,
                        ) < 1_500
                    }
                    (System.nanoTime() - began) / 1_000_000
                }.sorted()
        Log.i(
            TAG,
            "video ${width}x$height ${mbps}Mbps ${seconds}s size=${video.size} encodeMs=$encodeMs target=${targetMiB}MiB",
        )
        Log.i(
            TAG,
            "startMs=$startMs readAtStartMiB=${readAtStart shr 20} maxAllocatedMiB=${maxAllocated shr 20} " +
                "bufferedMs max=$maxBufferedMs min=$minBufferedMs stalls=$playStalls " +
                "heapDeltaMiB=${(maxHeap - heapBefore) shr 20} pssDeltaMiB=${(maxPss - pssBefore) / 1024}",
        )
        Log.i(TAG, "seekMs median=${seekTimes[seekTimes.size / 2]} max=${seekTimes.last()} all=$seekTimes")
    }

    private companion object {
        const val TAG = "VaultVideoBenchmark"
        const val ARGUMENT = "vaultBenchmark"
    }
}
