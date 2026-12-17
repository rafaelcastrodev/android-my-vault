package dev.myvault.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.security.SecureRandom

class VaultObjectCipherTest {
    private val keyset = ContentKeyset.generate(TEST_SEGMENT_SIZE)
    private val cipher = VaultObjectCipher(keyset)
    private val random = SecureRandom()

    /** Plaintext of four segments: the first is shorter because it shares space with the Tink header. */
    private val firstSegmentPlaintext = TEST_SEGMENT_SIZE - TINK_HEADER_SIZE - TAG_SIZE
    private val segmentPlaintext = TEST_SEGMENT_SIZE - TAG_SIZE
    private val fourSegments = content(firstSegmentPlaintext + segmentPlaintext * 2 + 100)

    /** Offset of ciphertext segment [index] (index >= 1) in the envelope file. */
    private fun segmentStart(index: Int) = VaultObjectFormat.HEADER_SIZE + TEST_SEGMENT_SIZE * index

    @Test
    fun emptyObjectRoundTrips() {
        val name = names.next()
        val ciphertext = cipher.encrypt(ByteArray(0), name)
        assertEquals(VaultObjectFormat.HEADER_SIZE + TINK_HEADER_SIZE + TAG_SIZE, ciphertext.size)
        assertArrayEquals(ByteArray(0), cipher.decrypt(ciphertext, name))
        assertArrayEquals(ByteArray(0), cipher.decryptSeekable(ciphertext, name))
    }

    @Test
    fun smallObjectRoundTrips() {
        val name = names.next()
        val plaintext = "pequeno".toByteArray()
        val ciphertext = cipher.encrypt(plaintext, name)
        assertArrayEquals(plaintext, cipher.decrypt(ciphertext, name))
        assertArrayEquals(plaintext, cipher.decryptSeekable(ciphertext, name))
    }

    @Test
    fun randomBytesOfRandomSizesRoundTrip() {
        repeat(40) {
            val name = names.next()
            val plaintext = ByteArray(random.nextInt(TEST_SEGMENT_SIZE * 5)).also(random::nextBytes)
            val ciphertext = cipher.encrypt(plaintext, name, ObjectKind.THUMBNAIL)
            assertArrayEquals(plaintext, cipher.decrypt(ciphertext, name, ObjectKind.THUMBNAIL))
            assertArrayEquals(plaintext, cipher.decryptSeekable(ciphertext, name, ObjectKind.THUMBNAIL))
        }
    }

    @Test
    fun segmentBoundarySizesRoundTrip() {
        val sizes =
            listOf(1, firstSegmentPlaintext - 1, firstSegmentPlaintext, firstSegmentPlaintext + 1) +
                listOf(firstSegmentPlaintext + segmentPlaintext, firstSegmentPlaintext + segmentPlaintext + 1)
        sizes.forEach { size ->
            val name = names.next()
            val plaintext = content(size)
            val ciphertext = cipher.encrypt(plaintext, name)
            assertArrayEquals("size $size", plaintext, cipher.decrypt(ciphertext, name))
            assertArrayEquals("size $size", plaintext, cipher.decryptSeekable(ciphertext, name))
        }
    }

    @Test
    fun channelsRoundTripAndInteroperateWithStreams() {
        val name = names.next()
        val plaintext = fourSegments
        val out = ByteArrayOutputStream()
        cipher.newEncryptingChannel(Channels.newChannel(out), ObjectKind.CONTENT, name).use { channel ->
            val buffer = ByteBuffer.wrap(plaintext)
            while (buffer.hasRemaining()) channel.write(buffer)
        }
        val ciphertext = out.toByteArray()
        assertArrayEquals(plaintext, cipher.decrypt(ciphertext, name))
        val decrypted =
            cipher
                .newDecryptingChannel(Channels.newChannel(ByteArrayInputStream(ciphertext)), ObjectKind.CONTENT, name)
                .use { Channels.newInputStream(it).readBytes() }
        assertArrayEquals(plaintext, decrypted)
        assertArrayEquals(plaintext, cipher.decryptSeekable(cipher.encrypt(plaintext, name), name))
    }

    @Test
    fun envelopeHeaderNamesFormatVersionAndPrimaryKey() {
        val ciphertext = cipher.encrypt(content(10), names.next())
        assertArrayEquals("MVLT".toByteArray(), ciphertext.copyOfRange(0, 4))
        assertEquals(VaultObjectFormat.CURRENT_VERSION, ciphertext[4].toInt())
        assertEquals(keyset.primaryKeyId, ByteBuffer.wrap(ciphertext, 5, 4).getInt())
        assertEquals(TINK_HEADER_SIZE, ciphertext[VaultObjectFormat.HEADER_SIZE].toInt())
    }

    @Test
    fun seekableChannelReadsArbitraryRanges() {
        val name = names.next()
        val plaintext = content(TEST_SEGMENT_SIZE * 7 + 123)
        val source = InMemorySeekableChannel(cipher.encrypt(plaintext, name))
        val channel = cipher.newSeekableDecryptingChannel(source, ObjectKind.CONTENT, name)
        channel.use {
            assertEquals(plaintext.size.toLong(), it.size())
            repeat(300) {
                val position = random.nextInt(plaintext.size)
                val length = 1 + random.nextInt(TEST_SEGMENT_SIZE * 2)
                val buffer = ByteBuffer.allocate(length)
                channel.position(position.toLong())
                channel.readFully(buffer)
                val expected = plaintext.copyOfRange(position, minOf(plaintext.size, position + length))
                assertArrayEquals(expected, buffer.array().copyOf(buffer.position()))
            }
            channel.position(plaintext.size.toLong())
            assertEquals(-1, channel.read(ByteBuffer.allocate(8)))
            channel.position(plaintext.size + 10_000L)
            assertEquals(-1, channel.read(ByteBuffer.allocate(8)))
        }
    }

    @Test
    fun everyCorruptedByteIsDetected() {
        val name = names.next()
        val ciphertext = cipher.encrypt(content(firstSegmentPlaintext + 900), name)
        for (index in ciphertext.indices) {
            val corrupted = ciphertext.copyOf().also { it[index] = (it[index].toInt() xor 0x01).toByte() }
            val expected =
                when (index) {
                    in 0..3 -> VaultCryptoException.InvalidFormat::class.java
                    4 -> VaultCryptoException.UnsupportedVersion::class.java
                    in 5..8 -> KEY_NOT_FOUND
                    else -> AUTH_FAILED
                }
            assertCryptoFailure(expected, "stream, byte $index") { cipher.decrypt(corrupted, name) }
            assertCryptoFailure(expected, "seekable, byte $index") { cipher.decryptSeekable(corrupted, name) }
        }
    }

    @Test
    fun everyTruncationIsDetected() {
        val name = names.next()
        val ciphertext = cipher.encrypt(content(firstSegmentPlaintext + segmentPlaintext + 50), name)
        val headerEnd = VaultObjectFormat.HEADER_SIZE + VaultObjectFormat.MIN_TINK_CIPHERTEXT_SIZE
        for (length in 0 until ciphertext.size) {
            val truncated = ciphertext.copyOf(length)
            val expected =
                if (length < headerEnd) {
                    VaultCryptoException.Truncated::class.java
                } else {
                    AUTH_FAILED
                }
            assertCryptoFailure(expected, "stream, length $length") { cipher.decrypt(truncated, name) }
            assertCryptoFailure(expected, "seekable, length $length") { cipher.decryptSeekable(truncated, name) }
        }
    }

    @Test
    fun truncationAtSegmentBoundaryIsDetected() {
        val name = names.next()
        val ciphertext = cipher.encrypt(fourSegments, name)
        listOf(segmentStart(1), segmentStart(2), segmentStart(3)).forEach { cut ->
            val truncated = ciphertext.copyOf(cut)
            assertCryptoFailure(AUTH_FAILED) { cipher.decrypt(truncated, name) }
            assertCryptoFailure(AUTH_FAILED) { cipher.decryptSeekable(truncated, name) }
        }
    }

    @Test
    fun reorderedRemovedOrDuplicatedSegmentsAreDetected() {
        val name = names.next()
        val ciphertext = cipher.encrypt(fourSegments, name)

        fun segment(index: Int) = ciphertext.copyOfRange(segmentStart(index), segmentStart(index + 1))
        val prefix = ciphertext.copyOfRange(0, segmentStart(1))
        val tail = ciphertext.copyOfRange(segmentStart(3), ciphertext.size)
        val variants =
            mapOf(
                "swap 1-2" to prefix + segment(2) + segment(1) + tail,
                "remove 1" to prefix + segment(2) + tail,
                "remove 2" to prefix + segment(1) + tail,
                "duplicate 1" to prefix + segment(1) + segment(1) + segment(2) + tail,
                "remove last" to prefix + segment(1) + segment(2),
                "last moved before 2" to prefix + segment(1) + tail + segment(2),
            )
        variants.forEach { (label, variant) ->
            assertCryptoFailure(AUTH_FAILED, label) { cipher.decrypt(variant, name) }
            assertCryptoFailure(AUTH_FAILED, label) { cipher.decryptSeekable(variant, name) }
        }
    }

    @Test
    fun authenticationFailureIsNeverEndOfStream() {
        val name = names.next()
        val ciphertext = cipher.encrypt(fourSegments, name)
        val target = segmentStart(2) + 10
        val corrupted = ciphertext.copyOf().also { it[target] = (it[target] + 1).toByte() }
        val input = cipher.newDecryptingStream(ByteArrayInputStream(corrupted), ObjectKind.CONTENT, name)
        val buffer = ByteArray(1000)
        var delivered = 0
        val failure =
            assertThrowsType<VaultCryptoException.AuthenticationFailed> {
                while (true) {
                    val read = input.read(buffer)
                    check(read >= 0) { "corruption reported as end of stream" }
                    delivered += read
                }
            }
        assertTrue(failure.message!!.isNotEmpty())
        // Only segments before the corrupted one were released.
        assertTrue(delivered <= firstSegmentPlaintext + segmentPlaintext)
        // The failure is sticky.
        assertThrowsType<VaultCryptoException.AuthenticationFailed> { input.read(buffer) }
    }

    @Test
    fun seekableReadsAuthenticateOnlyTouchedSegments() {
        val name = names.next()
        val ciphertext = cipher.encrypt(fourSegments, name)
        val target = segmentStart(2) + 10
        val corrupted = ciphertext.copyOf().also { it[target] = (it[target] + 1).toByte() }
        val source = InMemorySeekableChannel(corrupted)
        cipher.newSeekableDecryptingChannel(source, ObjectKind.CONTENT, name).use { channel ->
            val firstSegment = ByteBuffer.allocate(100)
            channel.position(0)
            assertEquals(100, channel.read(firstSegment))
            assertArrayEquals(fourSegments.copyOf(100), firstSegment.array())
            val corruptedSegment = (firstSegmentPlaintext + segmentPlaintext + 5).toLong()
            repeat(2) {
                channel.position(corruptedSegment)
                assertThrowsType<VaultCryptoException.AuthenticationFailed> { channel.read(ByteBuffer.allocate(10)) }
            }
            channel.position(firstSegmentPlaintext + 5L)
            assertEquals(10, channel.read(ByteBuffer.allocate(10)))
        }
    }

    @Test
    fun swappedAssociatedDataFails() {
        val name = names.next()
        val ciphertext = cipher.encrypt(content(500), name)
        val otherName = names.next()
        assertCryptoFailure(AUTH_FAILED) { cipher.decrypt(ciphertext, otherName) }
        assertCryptoFailure(AUTH_FAILED) {
            cipher.decrypt(ciphertext, name, ObjectKind.THUMBNAIL)
        }
        assertCryptoFailure(AUTH_FAILED) { cipher.decryptSeekable(ciphertext, otherName) }
        assertCryptoFailure(AUTH_FAILED) {
            cipher.decryptSeekable(ciphertext, name, ObjectKind.THUMBNAIL)
        }
    }

    @Test
    fun missingKeyIsReported() {
        val name = names.next()
        val ciphertext = VaultObjectCipher(ContentKeyset.generate(TEST_SEGMENT_SIZE)).encrypt(content(100), name)
        assertCryptoFailure(KEY_NOT_FOUND) { cipher.decrypt(ciphertext, name) }
        assertCryptoFailure(KEY_NOT_FOUND) { cipher.decryptSeekable(ciphertext, name) }
    }

    @Test
    fun wrongKeyWithMatchingIdFails() {
        val name = names.next()
        val other = ContentKeyset.generate(TEST_SEGMENT_SIZE)
        val ciphertext = VaultObjectCipher(other).encrypt(content(100), name)
        // Relabel the object with this keyset's key id: the key is found but is the wrong one.
        ByteBuffer.wrap(ciphertext, 5, 4).putInt(keyset.primaryKeyId)
        assertCryptoFailure(AUTH_FAILED) { cipher.decrypt(ciphertext, name) }
        assertCryptoFailure(AUTH_FAILED) { cipher.decryptSeekable(ciphertext, name) }
    }

    @Test
    fun unknownFormatVersionsAreRejected() {
        val name = names.next()
        val ciphertext = cipher.encrypt(content(100), name)
        listOf(0, 2, 127, 255).forEach { version ->
            val changed = ciphertext.copyOf().also { it[4] = version.toByte() }
            val error = assertThrowsType<VaultCryptoException.UnsupportedVersion> { cipher.decrypt(changed, name) }
            assertEquals(version, error.formatVersion)
            assertThrowsType<VaultCryptoException.UnsupportedVersion> { cipher.decryptSeekable(changed, name) }
        }
    }

    @Test
    fun randomBytesAreNotAVaultObject() {
        val name = names.next()
        repeat(50) {
            val garbage = ByteArray(1 + random.nextInt(20_000)).also(random::nextBytes)
            assertThrowsType<VaultCryptoException> { cipher.decrypt(garbage, name) }
            val framed = VaultObjectFormat.encodeHeader(ObjectHeader(1, keyset.primaryKeyId)) + garbage
            assertThrowsType<VaultCryptoException> { cipher.decrypt(framed, name) }
            assertThrowsType<VaultCryptoException> { cipher.decryptSeekable(framed, name) }
        }
    }

    @Test
    fun saltAndNoncePrefixAreDistinctAcrossEncryptions() {
        val name = names.next()
        val plaintext = content(64)
        val headers =
            List(N_ENCRYPTIONS) {
                val ciphertext = cipher.encrypt(plaintext, name)
                val start = VaultObjectFormat.HEADER_SIZE
                val tinkHeader = ciphertext.copyOfRange(start, start + TINK_HEADER_SIZE)
                Triple(
                    tinkHeader.copyOfRange(1, 33).toList(),
                    tinkHeader.copyOfRange(33, 40).toList(),
                    ciphertext.toList(),
                )
            }
        assertEquals("salts", N_ENCRYPTIONS, headers.map { it.first }.toSet().size)
        assertEquals("nonce prefixes", N_ENCRYPTIONS, headers.map { it.second }.toSet().size)
        assertEquals("ciphertexts", N_ENCRYPTIONS, headers.map { it.third }.toSet().size)
    }

    @Test
    fun sourceIoErrorsAreNotReportedAsAuthenticationFailures() {
        val name = names.next()
        val ciphertext = cipher.encrypt(fourSegments, name)
        listOf(VaultObjectFormat.HEADER_SIZE + 10, segmentStart(2) + 3).forEach { failAfter ->
            val failure = IOException("source failure")
            val source = FailingInputStream(ciphertext, failAfter, failure)
            val input = cipher.newDecryptingStream(source, ObjectKind.CONTENT, name)
            val thrown = assertThrowsType<IOException> { input.readBytes() }
            assertTrue("failAfter=$failAfter", thrown === failure)
        }
    }

    @Test
    fun objectNameMustBeAPhysicalName() {
        assertThrowsType<IllegalArgumentException> { cipher.encrypt(content(1), "IMG_0001.jpg") }
        assertThrowsType<IllegalArgumentException> { cipher.decrypt(cipher.encrypt(content(1), names.next()), "../x") }
    }

    private companion object {
        const val N_ENCRYPTIONS = 1000
        val AUTH_FAILED = VaultCryptoException.AuthenticationFailed::class.java
        val KEY_NOT_FOUND = VaultCryptoException.KeyNotFound::class.java
    }
}
