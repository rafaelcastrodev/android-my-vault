package dev.myvault.core.crypto

import org.junit.Assert.assertTrue
import org.junit.Test

/** The space check (ADR 0010, D2) relies on this bound never being below the stored size. */
class CiphertextSizeTest {
    private fun assertBound(
        cipher: VaultObjectCipher,
        size: Int,
    ) {
        val actual = cipher.encrypt(content(size), names.next()).size.toLong()
        val bound = cipher.ciphertextSizeUpperBound(size.toLong())
        assertTrue("size $size: bound $bound < actual $actual", bound >= actual)
        assertTrue("size $size: bound $bound > actual $actual + 16", bound <= actual + TAG_SIZE)
    }

    @Test
    fun boundCoversEveryLayoutAroundSegmentEdges() {
        val cipher = VaultObjectCipher(ContentKeyset.generate(TEST_SEGMENT_SIZE))
        val perSegment = TEST_SEGMENT_SIZE - TAG_SIZE
        val firstSegment = perSegment - TINK_HEADER_SIZE
        val sizes =
            listOf(0, 1, 100) +
                (-2..2).flatMap { delta ->
                    listOf(
                        firstSegment + delta,
                        firstSegment + perSegment + delta,
                        firstSegment + 4 * perSegment + delta,
                    )
                }
        sizes.filter { it >= 0 }.forEach { assertBound(cipher, it) }
    }

    @Test
    fun boundUsesTheDefaultSegmentSize() {
        val cipher = VaultObjectCipher(ContentKeyset.generate())
        listOf(0, 65_000, 65_480, 65_481, 200_000).forEach { assertBound(cipher, it) }
    }
}
