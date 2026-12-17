package dev.myvault.core.crypto

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.storage.ObjectNameGenerator
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.SecureRandom
import java.util.Random
import java.util.UUID

/**
 * D3 (ADR 0008): Tink segment size candidates on the device. Opt-in with
 * `-e vaultBenchmark segment`; skipped in the normal suite. Logs timings
 * only (tag [TAG]).
 *
 * Per candidate and round: encryption and sequential decryption throughput
 * of a [plaintextMiB] object in private storage (encryption includes the
 * final `fsync`), latency of 16 KiB reads at random positions inside one
 * open seekable channel, and latency of a "seek" as Media3 performs it
 * (new channel + position + 16 KiB read). Candidate order rotates every
 * round, with a pause between rounds, because device state drifted between
 * runs in M2.
 */
@RunWith(AndroidJUnit4::class)
class SegmentSizeBenchmarkTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.noBackupFilesDir, "bench-${UUID.randomUUID()}").apply { mkdirs() }
    private val names = ObjectNameGenerator()
    private val plaintextMiB = arguments.getString("vaultBenchmarkMiB")?.toInt() ?: 64
    private val rounds = arguments.getString("vaultBenchmarkRounds")?.toInt() ?: 3
    private val pauseSeconds = arguments.getString("vaultBenchmarkPauseS")?.toLong() ?: 30

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    private data class Sample(
        val segment: Int,
        val round: Int,
        val encryptMiBs: Double,
        val decryptMiBs: Double,
        val openMs: Double,
        val readMedianMs: Double,
        val readP95Ms: Double,
        val seekMedianMs: Double,
        val seekP95Ms: Double,
    )

    private val block = ByteArray(1 shl 20).also(SecureRandom()::nextBytes)

    private fun measure(
        segment: Int,
        round: Int,
        mib: Int,
    ): Sample {
        val cipher = VaultObjectCipher(ContentKeyset.generate(segment))
        val name = names.next()
        val file = File(directory, name)
        val size = mib.toLong() shl 20

        var start = SystemClock.elapsedRealtimeNanos()
        FileOutputStream(file).use { out ->
            cipher.newEncryptingStream(out.buffered(1 shl 16), ObjectKind.CONTENT, name).use { encrypting ->
                repeat(mib) {
                    var offset = 0
                    while (offset < block.size) {
                        encrypting.write(block, offset, CHUNK)
                        offset += CHUNK
                    }
                }
            }
        }
        FileOutputStream(file, true).use { it.fd.sync() }
        val encryptSeconds = (SystemClock.elapsedRealtimeNanos() - start) / 1e9

        start = SystemClock.elapsedRealtimeNanos()
        var total = 0L
        file.inputStream().buffered(1 shl 16).use { input ->
            val decrypting = cipher.newDecryptingStream(input, ObjectKind.CONTENT, name)
            val buffer = ByteArray(CHUNK)
            while (true) {
                val read = decrypting.read(buffer)
                if (read < 0) break
                total += read
            }
        }
        val decryptSeconds = (SystemClock.elapsedRealtimeNanos() - start) / 1e9
        check(total == size)

        val random = Random(round * 31L + segment)
        val reads = ArrayList<Double>()
        var openMs: Double
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { source ->
            start = SystemClock.elapsedRealtimeNanos()
            val channel = cipher.newSeekableDecryptingChannel(source, ObjectKind.CONTENT, name)
            check(channel.size() == size)
            openMs = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
            val buffer = ByteBuffer.allocate(READ_SIZE)
            repeat(RANDOM_READS) {
                buffer.clear()
                val position = (random.nextDouble() * (size - READ_SIZE)).toLong()
                val readStart = SystemClock.elapsedRealtimeNanos()
                channel.position(position)
                while (buffer.hasRemaining()) check(channel.read(buffer) > 0)
                reads += (SystemClock.elapsedRealtimeNanos() - readStart) / 1e6
            }
        }

        val seeks = ArrayList<Double>()
        repeat(SEEKS) {
            val buffer = ByteBuffer.allocate(READ_SIZE)
            val position = (random.nextDouble() * (size - READ_SIZE)).toLong()
            val seekStart = SystemClock.elapsedRealtimeNanos()
            FileChannel.open(file.toPath(), StandardOpenOption.READ).use { source ->
                cipher.newSeekableDecryptingChannel(source, ObjectKind.CONTENT, name).use { channel ->
                    channel.position(position)
                    while (buffer.hasRemaining()) check(channel.read(buffer) > 0)
                }
            }
            seeks += (SystemClock.elapsedRealtimeNanos() - seekStart) / 1e6
        }
        file.delete()

        return Sample(
            segment = segment,
            round = round,
            encryptMiBs = mib / encryptSeconds,
            decryptMiBs = mib / decryptSeconds,
            openMs = openMs,
            readMedianMs = reads.percentile(0.5),
            readP95Ms = reads.percentile(0.95),
            seekMedianMs = seeks.percentile(0.5),
            seekP95Ms = seeks.percentile(0.95),
        )
    }

    private fun List<Double>.percentile(p: Double): Double = sorted()[((size - 1) * p).toInt()]

    private fun Sample.line() =
        "segment=${segment / 1024}KiB round=$round " +
            "encrypt_MiBps=${"%.1f".format(encryptMiBs)} decrypt_MiBps=${"%.1f".format(decryptMiBs)} " +
            "open_ms=${"%.2f".format(openMs)} " +
            "read16k_median_ms=${"%.3f".format(readMedianMs)} read16k_p95_ms=${"%.3f".format(readP95Ms)} " +
            "seek16k_median_ms=${"%.3f".format(seekMedianMs)} seek16k_p95_ms=${"%.3f".format(seekP95Ms)}"

    @Test
    fun measureSegmentSizes() {
        assumeTrue("benchmark runs only with -e $ARGUMENT segment", arguments.getString(ARGUMENT) == "segment")
        CANDIDATES.forEach { measure(it, round = 0, mib = 8) } // warm-up, discarded
        val samples = ArrayList<Sample>()
        for (round in 1..rounds) {
            if (round > 1) Thread.sleep(pauseSeconds * 1000)
            val order = CANDIDATES.indices.map { CANDIDATES[(it + round - 1) % CANDIDATES.size] }
            order.forEach { segment ->
                val sample = measure(segment, round, plaintextMiB)
                samples += sample
                Log.i(TAG, sample.line())
            }
        }
        CANDIDATES.forEach { segment ->
            val own = samples.filter { it.segment == segment }

            fun median(selector: (Sample) -> Double) = own.map(selector).percentile(0.5)
            Log.i(
                TAG,
                "summary segment=${segment / 1024}KiB runs=${own.size} object_MiB=$plaintextMiB " +
                    "encrypt_MiBps=${"%.1f".format(median { it.encryptMiBs })} " +
                    "decrypt_MiBps=${"%.1f".format(median { it.decryptMiBs })} " +
                    "open_ms=${"%.2f".format(median { it.openMs })} " +
                    "read16k_median_ms=${"%.3f".format(median { it.readMedianMs })} " +
                    "read16k_p95_ms=${"%.3f".format(median { it.readP95Ms })} " +
                    "seek16k_median_ms=${"%.3f".format(median { it.seekMedianMs })} " +
                    "seek16k_p95_ms=${"%.3f".format(median { it.seekP95Ms })}",
            )
        }
    }

    private companion object {
        const val TAG = "VaultCryptoBenchmark"
        const val ARGUMENT = "vaultBenchmark"
        const val CHUNK = 64 * 1024
        const val READ_SIZE = 16 * 1024
        const val RANDOM_READS = 200
        const val SEEKS = 100
        val CANDIDATES = listOf(64 * 1024, 256 * 1024, 1024 * 1024)
    }
}
