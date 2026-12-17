package dev.myvault.core.security

import dev.myvault.core.crypto.ContentKeyset
import dev.myvault.core.crypto.VaultObjectCipher

/**
 * Keys opened from a slot, held only in memory while the vault is unlocked
 * (ADR 0003, ADR 0008 D1). [close] wipes the database key and drops the
 * keyset; Tink's key objects cannot be overwritten, so their memory is
 * released only by garbage collection (best effort).
 */
class UnlockedVaultKeys internal constructor(
    keyset: ContentKeyset,
    databaseKey: ByteArray,
) : AutoCloseable {
    private var keyset: ContentKeyset? = keyset
    private var cipher: VaultObjectCipher? = VaultObjectCipher(keyset)
    private val databaseKey: ByteArray = databaseKey.copyOf()

    @get:Synchronized
    val isClosed: Boolean get() = keyset == null

    /** Cipher for vault objects. @throws IllegalStateException after [close]. */
    @get:Synchronized
    val objectCipher: VaultObjectCipher get() = checkNotNull(cipher) { CLOSED }

    @get:Synchronized
    internal val contentKeyset: ContentKeyset get() = checkNotNull(keyset) { CLOSED }

    /** Copy of the 256-bit database key for `VaultDatabaseFactory.open`; the caller wipes it. */
    @Synchronized
    fun copyDatabaseKey(): ByteArray {
        check(keyset != null) { CLOSED }
        return databaseKey.copyOf()
    }

    /** Encoded payload v1 (ADR 0008, D2) for sealing another slot; the caller wipes it. */
    @Synchronized
    internal fun encodePayload(): ByteArray {
        val payload = KeyPayload(databaseKey.copyOf(), contentKeyset.serialize())
        try {
            return payload.encode()
        } finally {
            payload.wipe()
        }
    }

    @Synchronized
    override fun close() {
        databaseKey.fill(0)
        keyset = null
        cipher = null
    }

    override fun toString(): String = "UnlockedVaultKeys(closed=$isClosed)"

    private companion object {
        const val CLOSED = "Vault keys closed"
    }
}
