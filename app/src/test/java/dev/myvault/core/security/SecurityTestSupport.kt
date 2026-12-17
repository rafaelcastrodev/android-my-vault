package dev.myvault.core.security

import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator

/** In-memory stand-in for the Keystore HMAC key `K_pin` (JVM tests only). */
class FakeSlotKeyStore : SlotKeyStore {
    private var key: SlotKey? = null
    var failWith: GeneralSecurityException? = null
    var created = 0
        private set

    override fun get(): SlotKey? {
        failWith?.let { throw it }
        return key
    }

    override fun create(): SlotKey {
        failWith?.let { throw it }
        created++
        return JcaSlotKey(KeyGenerator.getInstance("HmacSHA256").apply { init(256) }.generateKey()).also { key = it }
    }

    override fun delete() {
        key = null
    }
}

fun pin(digits: String): Pin = Pin.of(digits.toCharArray())

fun ByteArray.containsSequence(needle: ByteArray): Boolean {
    if (needle.isEmpty() || needle.size > size) return false
    outer@ for (start in 0..size - needle.size) {
        for (offset in needle.indices) {
            if (this[start + offset] != needle[offset]) continue@outer
        }
        return true
    }
    return false
}

fun String.hexToBytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
