package dev.myvault.core.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.security.SecureRandom

class PinSlotTest {
    private val random = SecureRandom()
    private val store = FakeSlotKeyStore()
    private val slotKey = store.create()
    private val payload = ByteArray(160).also(random::nextBytes)
    private val goodPin = pin("802613")
    private val file = PinSlot.seal(payload, goodPin, slotKey, random)

    private inline fun <reified T : VaultKeyException> assertFails(
        message: String = "",
        block: () -> Unit,
    ): T {
        try {
            block()
        } catch (e: VaultKeyException) {
            if (e is T) return e
            fail("$message: expected ${T::class.simpleName}, got ${e::class.simpleName}")
        }
        fail("$message: expected ${T::class.simpleName}, slot opened")
        throw AssertionError()
    }

    @Test
    fun roundTrips() {
        assertArrayEquals(payload, PinSlot.open(file, pin("802613"), slotKey))
    }

    @Test
    fun headerRecordsVersionKdfIterationsAndSalt() {
        assertArrayEquals("MVKS".toByteArray(), file.copyOfRange(0, 4))
        assertEquals(PinSlot.CURRENT_VERSION, file[4].toInt())
        assertEquals(PinSlot.KDF_PBKDF2_HMAC_SHA256, file[5].toInt())
        assertEquals(PinSlot.V1_ITERATIONS, ByteBuffer.wrap(file, 6, 4).getInt())
        assertTrue(PinSlot.V1_ITERATIONS >= 600_000)
        // header + IV + payload + GCM tag + HMAC tag
        assertEquals(PinSlot.HEADER_SIZE + 12 + payload.size + 16 + 32, file.size)
    }

    @Test
    fun wrongPinIsReportedAsInvalidPin() {
        listOf("802614", "000000", "208613").forEach { wrong ->
            assertFails<VaultKeyException.InvalidPin>(wrong) { PinSlot.open(file, pin(wrong), slotKey) }
        }
    }

    @Test
    fun everyTamperedHeaderByteIsRejected() {
        for (index in 0 until PinSlot.HEADER_SIZE) {
            val tampered = file.copyOf().also { it[index] = (it[index].toInt() xor 0x01).toByte() }
            try {
                PinSlot.open(tampered, goodPin, slotKey)
                fail("header byte $index: slot opened")
            } catch (e: VaultKeyException) {
                val expected =
                    e is VaultKeyException.SlotCorrupted ||
                        (index == 4 && e is VaultKeyException.UnsupportedSlotVersion)
                assertTrue("header byte $index: ${e::class.simpleName}", expected)
            }
        }
    }

    @Test
    fun everyTamperedBodyByteIsRejectedBeforeKdf() {
        for (index in PinSlot.HEADER_SIZE until file.size) {
            val tampered = file.copyOf().also { it[index] = (it[index].toInt() xor 0x80).toByte() }
            assertFails<VaultKeyException.SlotCorrupted>("byte $index") { PinSlot.open(tampered, goodPin, slotKey) }
        }
    }

    @Test
    fun forgedIterationCountIsRejected() {
        listOf(1, PinSlot.V1_ITERATIONS - 1, PinSlot.V1_ITERATIONS + 1, Int.MAX_VALUE).forEach { iterations ->
            val forged = file.copyOf().also { ByteBuffer.wrap(it, 6, 4).putInt(iterations) }
            assertFails<VaultKeyException.SlotCorrupted>("$iterations") { PinSlot.parseHeader(forged) }
        }
    }

    @Test
    fun unknownSlotVersionIsTyped() {
        listOf(0, 2, 255).forEach { version ->
            val changed = file.copyOf().also { it[4] = version.toByte() }
            val error =
                assertFails<VaultKeyException.UnsupportedSlotVersion> { PinSlot.open(changed, goodPin, slotKey) }
            assertEquals(version, error.slotVersion)
        }
    }

    @Test
    fun truncatedOrOversizedFilesAreRejected() {
        listOf(0, 3, PinSlot.HEADER_SIZE, PinSlot.HEADER_SIZE + 59, file.size - 1).forEach { length ->
            assertFails<VaultKeyException.SlotCorrupted>(
                "length $length",
            ) { PinSlot.open(file.copyOf(length), goodPin, slotKey) }
        }
        val oversized = file + ByteArray(PinSlot.MAX_FILE_SIZE)
        assertFails<VaultKeyException.SlotCorrupted> { PinSlot.open(oversized, goodPin, slotKey) }
    }

    @Test
    fun otherDeviceKeyCannotOpen() {
        val otherKey = FakeSlotKeyStore().create()
        assertFails<VaultKeyException.SlotCorrupted> { PinSlot.open(file, goodPin, otherKey) }
    }

    @Test
    fun eachSealUsesFreshSaltAndIvs() {
        val again = PinSlot.seal(payload, goodPin, slotKey, random)
        val salt = { bytes: ByteArray -> bytes.copyOfRange(10, PinSlot.HEADER_SIZE).toList() }
        val iv = { bytes: ByteArray -> bytes.copyOfRange(PinSlot.HEADER_SIZE, PinSlot.HEADER_SIZE + 12).toList() }
        assertNotEquals(salt(file), salt(again))
        assertNotEquals(iv(file), iv(again))
        assertArrayEquals(payload, PinSlot.open(again, goodPin, slotKey))
    }

    @Test
    fun pinCheckNeedsTheDeviceKey() {
        // An attacker who forges a valid tag with another key still cannot test PINs:
        // the GCM key itself comes from K_pin, so the right PIN fails without it.
        val otherKey = FakeSlotKeyStore().create()
        val unsigned = file.copyOf(file.size - 32)
        val forged = unsigned + otherKey.hmac("dev.myvault/slot-mac".toByteArray() + unsigned)
        assertFails<VaultKeyException.InvalidPin> { PinSlot.open(forged, goodPin, otherKey) }
    }

    @Test
    fun fileDoesNotContainPayloadOrPin() {
        assertFalse(file.containsSequence(payload.copyOfRange(0, 16)))
        assertFalse(file.containsSequence("802613".toByteArray()))
    }

    @Test
    fun verificationWithDerivedKeyNeedsTheMatchingHeader() {
        PinSlot.deriveNewKey(goodPin, slotKey, random).use { derived ->
            val sealed = PinSlot.seal(payload, derived, slotKey, random)
            assertArrayEquals(payload, PinSlot.open(sealed, derived, slotKey))
            assertArrayEquals(payload, PinSlot.open(sealed, pin("802613"), slotKey))
            assertFails<VaultKeyException.SlotCorrupted> { PinSlot.open(file, derived, slotKey) }
        }
    }

    @Test
    fun pbkdf2MatchesIndependentReference() {
        // Python hashlib.pbkdf2_hmac('sha256', b'123456', bytes(range(16)), 1000, 32)
        val expected = "6e3849111be8d3070634220666e93c55dbfd75e923f34d35716805464c0a7eaf".hexToBytes()
        assertArrayEquals(expected, PinKdf.derive(pin("123456"), ByteArray(16) { it.toByte() }, 1000))
    }
}
