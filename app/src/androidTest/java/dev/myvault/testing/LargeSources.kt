package dev.myvault.testing

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlin.random.Random

/** Large source files for streaming tests: a type signature followed by pseudo-random bytes. */
object LargeSources {
    /** `ftyp` box of an ISO-BMFF file: the importer detects a video. */
    val MP4_HEADER: ByteArray =
        byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + byteArrayOf(0, 0, 2, 0) + "isomavc1".toByteArray()

    /** Writes [size] bytes to [file] starting with [header]; returns the SHA-256 of the content. */
    fun write(
        file: File,
        size: Long,
        header: ByteArray = MP4_HEADER,
        seed: Int = 42,
    ): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.outputStream().buffered(1024 * 1024).use { out ->
            out.write(header)
            digest.update(header)
            val random = Random(seed)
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
        return digest.digest()
    }

    fun sha256(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1024 * 1024)
        input.use {
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
