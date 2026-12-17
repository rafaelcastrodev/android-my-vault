package dev.myvault.core.security

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.util.UUID

/**
 * D4 (ADR 0008): PBKDF2-HMAC-SHA256 cost on the device, to fix the
 * iteration count of slot version 1 (target 300–500 ms, floor 600 000).
 * Opt-in with `-e vaultBenchmark pbkdf2`; logs timings only (tag [TAG]).
 * Candidate order rotates every round, with a pause between rounds. A
 * final pass measures slot creation, complete unlocks and a PIN change
 * with the real Keystore and the current [PinSlot.V1_ITERATIONS].
 */
@RunWith(AndroidJUnit4::class)
class PinKdfBenchmarkTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val rounds = arguments.getString("vaultBenchmarkRounds")?.toInt() ?: 3
    private val pauseSeconds = arguments.getString("vaultBenchmarkPauseS")?.toLong() ?: 20
    private val candidates =
        arguments.getString("vaultBenchmarkIterations")?.split(',')?.map { it.trim().toInt() }
            ?: listOf(600_000, 800_000, 1_000_000, 1_200_000, 1_500_000)

    private fun derivationMs(iterations: Int): Double {
        val salt = ByteArray(PinSlot.SALT_SIZE).also(SecureRandom()::nextBytes)
        val pin = Pin.of("802613".toCharArray())
        val start = SystemClock.elapsedRealtimeNanos()
        PinKdf.derive(pin, salt, iterations).fill(0)
        val elapsed = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
        pin.wipe()
        return elapsed
    }

    private fun List<Double>.median() = sorted()[(size - 1) / 2]

    @Test
    fun measurePbkdf2() {
        assumeTrue("benchmark runs only with -e $ARGUMENT pbkdf2", arguments.getString(ARGUMENT) == "pbkdf2")
        repeat(3) { derivationMs(100_000) } // warm-up, discarded
        val samples = candidates.associateWith { ArrayList<Double>() }
        for (round in 1..rounds) {
            if (round > 1) Thread.sleep(pauseSeconds * 1000)
            val order = candidates.indices.map { candidates[(it + round - 1) % candidates.size] }
            order.forEach { iterations ->
                val times = List(REPETITIONS) { derivationMs(iterations) }
                samples.getValue(iterations) += times
                Log.i(
                    TAG,
                    "pbkdf2 round=$round iterations=$iterations ms=${times.joinToString(",") { "%.0f".format(it) }}",
                )
            }
        }
        candidates.forEach { iterations ->
            val times = samples.getValue(iterations)
            Log.i(
                TAG,
                "summary pbkdf2 iterations=$iterations runs=${times.size} " +
                    "median_ms=${"%.0f".format(times.median())} min_ms=${"%.0f".format(times.min())} " +
                    "max_ms=${"%.0f".format(times.max())}",
            )
        }
        measureUnlock()
    }

    private fun measureUnlock() =
        runBlocking {
            val alias = "dev.myvault.test.${UUID.randomUUID()}"
            val directory = File(context.noBackupFilesDir, "bench-keys-${UUID.randomUUID()}")
            val store = KeystoreSlotKeyStore(alias)
            try {
                val manager = VaultKeyManager(directory, store)
                val start = SystemClock.elapsedRealtimeNanos()
                manager.create(Pin.of("802613".toCharArray())).close()
                val createMs = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                val unlocks =
                    List(REPETITIONS) {
                        val unlockStart = SystemClock.elapsedRealtimeNanos()
                        manager.unlock(Pin.of("802613".toCharArray())).close()
                        (SystemClock.elapsedRealtimeNanos() - unlockStart) / 1e6
                    }
                val changeStart = SystemClock.elapsedRealtimeNanos()
                manager.changePin(Pin.of("802613".toCharArray()), Pin.of("591847".toCharArray()))
                val changeMs = (SystemClock.elapsedRealtimeNanos() - changeStart) / 1e6
                Log.i(
                    TAG,
                    "summary slot iterations=${PinSlot.V1_ITERATIONS} create_ms=${"%.0f".format(createMs)} " +
                        "unlock_ms=${unlocks.joinToString(",") { "%.0f".format(it) }} " +
                        "change_pin_ms=${"%.0f".format(changeMs)}",
                )
            } finally {
                store.delete()
                directory.deleteRecursively()
            }
        }

    private companion object {
        const val TAG = "VaultKdfBenchmark"
        const val ARGUMENT = "vaultBenchmark"
        const val REPETITIONS = 3
    }
}
