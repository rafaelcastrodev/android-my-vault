package dev.myvault.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * Device-bound key of the PIN slot (`K_pin`, ADR 0008 D1): HMAC-SHA256
 * under a non-exportable key. Every PIN attempt needs one [hmac] call, so
 * guessing cannot leave the device.
 */
interface SlotKey {
    /** HMAC-SHA256 of [message] (32 bytes). */
    fun hmac(message: ByteArray): ByteArray

    companion object {
        const val MAC_SIZE = 32
        internal const val ALGORITHM = "HmacSHA256"
    }
}

/** Where [SlotKey]s live. Production: [KeystoreSlotKeyStore]; tests may supply a JCA fake. */
interface SlotKeyStore {
    fun get(): SlotKey?

    /** Generates a new key, replacing any key under the same name. */
    fun create(): SlotKey

    fun delete()
}

/**
 * `K_pin` in the Android Keystore (ADR 0008, D1): HMAC-SHA256, 256 bits,
 * usable only while the device is unlocked, no user authentication, no
 * StrongBox requirement (the target device has none).
 */
class KeystoreSlotKeyStore(
    private val alias: String = DEFAULT_ALIAS,
) : SlotKeyStore {
    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    override fun get(): SlotKey? = (keyStore().getKey(alias, null) as? SecretKey)?.let(::JcaSlotKey)

    override fun create(): SlotKey {
        delete()
        val spec =
            KeyGenParameterSpec
                .Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setKeySize(256)
                .setUnlockedDeviceRequired(true)
                .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, PROVIDER)
        generator.init(spec)
        return JcaSlotKey(generator.generateKey())
    }

    override fun delete() {
        val store = keyStore()
        if (store.containsAlias(alias)) store.deleteEntry(alias)
    }

    companion object {
        const val DEFAULT_ALIAS = "dev.myvault.pin_slot.v1"
        private const val PROVIDER = "AndroidKeyStore"
    }
}

/** HMAC-SHA256 [SlotKey] over any JCA secret key. */
internal class JcaSlotKey(
    private val key: SecretKey,
) : SlotKey {
    override fun hmac(message: ByteArray): ByteArray {
        val mac = Mac.getInstance(SlotKey.ALGORITHM)
        mac.init(key)
        return mac.doFinal(message)
    }
}
