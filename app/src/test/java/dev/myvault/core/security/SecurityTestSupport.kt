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

/** JCA stand-in for `K_bio` (JVM tests only): same cipher API, no authentication. */
class FakeBiometricKeyStore : BiometricKeyStore {
    private var key: javax.crypto.SecretKey? = null
    var invalidated = false
    var failWith: GeneralSecurityException? = null
    var deletes = 0
        private set
    var created = 0
        private set

    val hasKey: Boolean get() = key != null

    override fun newEncryptCipher(): javax.crypto.Cipher {
        failWith?.let { throw it }
        created++
        invalidated = false
        val generated = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        key = generated
        return javax.crypto.Cipher
            .getInstance(
                "AES/GCM/NoPadding",
            ).apply { init(javax.crypto.Cipher.ENCRYPT_MODE, generated) }
    }

    override fun decryptCipher(iv: ByteArray): javax.crypto.Cipher {
        failWith?.let { throw it }
        val current = key
        if (current == null || invalidated) throw BiometricKeyInvalidatedException()
        return javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(javax.crypto.Cipher.DECRYPT_MODE, current, javax.crypto.spec.GCMParameterSpec(128, iv))
        }
    }

    override fun delete() {
        deletes++
        key = null
    }
}

/** Controllable [BootClock]. */
class FakeBootClock(
    var elapsedMs: Long = 1_000_000,
    var boot: Int? = 1,
) : BootClock {
    override fun elapsedRealtimeMs(): Long = elapsedMs

    override fun bootCount(): Int? = boot
}

fun Pin.digits(): String = chars().concatToString()
