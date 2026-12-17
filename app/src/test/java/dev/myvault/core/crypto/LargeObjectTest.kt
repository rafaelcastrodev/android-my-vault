package dev.myvault.core.crypto

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Random

/**
 * Large objects are processed as streams: neither side holds the object in
 * memory, and the digest of the decrypted stream matches the source.
 */
class LargeObjectTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun digestOf(input: java.io.InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest()
    }

    private fun roundTrip(segmentSize: Int) {
        val cipher = VaultObjectCipher(ContentKeyset.generate(segmentSize))
        val name = names.next()
        val file = File(folder.root, name)
        file.outputStream().buffered().use { out ->
            cipher.newEncryptingStream(out, ObjectKind.CONTENT, name).use { encrypting ->
                GeneratedInputStream(SIZE).copyTo(encrypting, 64 * 1024)
            }
        }
        val segments = (SIZE + TINK_HEADER_SIZE + segmentSize - TAG_SIZE - 1) / (segmentSize - TAG_SIZE)
        assertEquals(SIZE + VaultObjectFormat.HEADER_SIZE + TINK_HEADER_SIZE + segments * TAG_SIZE, file.length())

        val expected = digestOf(GeneratedInputStream(SIZE))
        val actual =
            file.inputStream().buffered().use {
                digestOf(
                    cipher.newDecryptingStream(it, ObjectKind.CONTENT, name),
                )
            }
        assertEquals(expected.toList(), actual.toList())

        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { source ->
            cipher.newSeekableDecryptingChannel(source, ObjectKind.CONTENT, name).use { channel ->
                assertEquals(SIZE, channel.size())
                val random = Random(7)
                repeat(200) {
                    val position = (random.nextDouble() * SIZE).toLong()
                    val buffer = ByteBuffer.allocate(16 * 1024)
                    channel.position(position)
                    channel.readFully(buffer)
                    for (i in 0 until buffer.position()) {
                        assertEquals(byteAt(position + i), buffer.get(i))
                    }
                }
            }
        }
    }

    @Test
    fun largeObjectWithDefaultSegmentRoundTrips() = roundTrip(ContentKeyset.DEFAULT_SEGMENT_SIZE_BYTES)

    @Test
    fun largeObjectWithSmallSegmentsRoundTrips() = roundTrip(TEST_SEGMENT_SIZE * 16)

    private companion object {
        /** 48 MiB + 1 byte: not a multiple of any segment size. */
        const val SIZE = 48L * 1024 * 1024 + 1
    }
}
