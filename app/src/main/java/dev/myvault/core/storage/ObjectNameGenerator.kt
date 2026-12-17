package dev.myvault.core.storage

import java.security.SecureRandom

/**
 * Generates physical object names: 128 random bits as 32 lower-case hex
 * characters, with no relation to the original file (ADR 0004).
 */
class ObjectNameGenerator(
    private val random: SecureRandom = SecureRandom(),
) {
    fun next(): String {
        val bytes = ByteArray(NAME_BYTES)
        random.nextBytes(bytes)
        return bytes.toHex()
    }

    companion object {
        const val NAME_BYTES = 16
        val NAME_PATTERN = Regex("[0-9a-f]{${NAME_BYTES * 2}}")

        private val HEX = "0123456789abcdef".toCharArray()

        private fun ByteArray.toHex(): String {
            val chars = CharArray(size * 2)
            forEachIndexed { index, byte ->
                val value = byte.toInt() and 0xFF
                chars[index * 2] = HEX[value ushr 4]
                chars[index * 2 + 1] = HEX[value and 0x0F]
            }
            return String(chars)
        }
    }
}
