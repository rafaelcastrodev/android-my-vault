package dev.myvault.core.security

import android.content.Context
import dev.myvault.core.crypto.ContentKeyset
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.GeneralSecurityException
import java.security.SecureRandom

/**
 * Creates, opens and re-seals the PIN slot (ADR 0003 option B, ADR 0008):
 * the slot protects the payload holding the content keyset and the
 * independent database key. No UI, attempt limiting or biometric slot here
 * (M4). All work runs on [dispatcher]; nothing is logged.
 *
 * @param keyDirectory `noBackupFilesDir/vault/keys/` in production ([forApp]).
 */
class VaultKeyManager(
    keyDirectory: File,
    private val slotKeyStore: SlotKeyStore,
    private val random: SecureRandom = SecureRandom(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val slotFile = File(keyDirectory, PIN_SLOT_FILE_NAME)

    suspend fun isInitialized(): Boolean = withContext(dispatcher) { slotFile.isFile }

    /**
     * First access: generates `K_pin`, the content keyset and the database
     * key, seals them under [pin] and writes the slot atomically after
     * re-opening the written bytes. Any leftover `K_pin` without a slot file
     * protects nothing and is replaced.
     *
     * @throws VaultKeyException.AlreadyInitialized if a slot exists.
     */
    suspend fun create(pin: Pin): UnlockedVaultKeys =
        withContext(dispatcher) {
            if (slotFile.exists()) throw VaultKeyException.AlreadyInitialized()
            AtomicFiles.temporaryFor(slotFile).delete()
            val slotKey = keystoreCall { slotKeyStore.create() }
            val keyset = ContentKeyset.generate()
            val databaseKey = ByteArray(KeyPayload.DATABASE_KEY_SIZE).also(random::nextBytes)
            val payload = KeyPayload(databaseKey, keyset.serialize())
            try {
                writeSlot(payload, pin, slotKey)
                UnlockedVaultKeys(keyset, payload.databaseKey)
            } finally {
                payload.wipe()
            }
        }

    /**
     * Opens the slot with [pin].
     *
     * @throws VaultKeyException.InvalidPin for a wrong PIN; other subclasses
     *   for a missing, corrupted or unreadable slot or Keystore key.
     */
    suspend fun unlock(pin: Pin): UnlockedVaultKeys =
        withContext(dispatcher) {
            val payload = openSlot(pin)
            try {
                UnlockedVaultKeys(parseKeyset(payload), payload.databaseKey)
            } finally {
                payload.wipe()
            }
        }

    /** Re-seals the same payload under [newPin] with a new salt; media are not re-encrypted. */
    suspend fun changePin(
        currentPin: Pin,
        newPin: Pin,
    ) = withContext(dispatcher) {
        val payload = openSlot(currentPin)
        try {
            writeSlot(payload, newPin, currentSlotKey())
        } finally {
            payload.wipe()
        }
    }

    /**
     * Adds a new primary content key (old keys stay readable) and re-seals
     * the slot. Requires the PIN because no PIN-derived key is kept in memory.
     */
    suspend fun rotateContentKey(
        pin: Pin,
        segmentSizeBytes: Int = ContentKeyset.DEFAULT_SEGMENT_SIZE_BYTES,
    ): UnlockedVaultKeys =
        withContext(dispatcher) {
            val current = openSlot(pin)
            val rotated =
                try {
                    parseKeyset(current).rotate(segmentSizeBytes)
                } catch (e: VaultKeyException) {
                    current.wipe()
                    throw e
                }
            val payload = KeyPayload(current.databaseKey, rotated.serialize())
            try {
                writeSlot(payload, pin, currentSlotKey())
                UnlockedVaultKeys(rotated, payload.databaseKey)
            } finally {
                payload.wipe()
                current.serializedKeyset.fill(0)
            }
        }

    private fun currentSlotKey(): SlotKey =
        keystoreCall { slotKeyStore.get() } ?: throw VaultKeyException.KeyUnavailable()

    private fun openSlot(pin: Pin): KeyPayload {
        if (!slotFile.isFile) throw VaultKeyException.NotInitialized()
        val bytes = readSlotFile(slotFile)
        PinSlot.parseHeader(bytes)
        val slotKey = currentSlotKey()
        val encoded = PinSlot.open(bytes, pin, slotKey)
        try {
            return KeyPayload.decode(encoded) ?: throw VaultKeyException.SlotCorrupted()
        } finally {
            encoded.fill(0)
        }
    }

    /**
     * Writes a new slot (fresh salt) and, before it replaces the current one,
     * checks that the written bytes open through both layers to the same
     * payload. One PBKDF2 run: the check reuses the derived key.
     */
    private fun writeSlot(
        payload: KeyPayload,
        pin: Pin,
        slotKey: SlotKey,
    ) {
        val encoded = payload.encode()
        try {
            PinSlot.deriveNewKey(pin, slotKey, random).use { derived ->
                val file = PinSlot.seal(encoded, derived, slotKey, random)
                AtomicFiles.write(slotFile, file) { written ->
                    val reopened = PinSlot.open(readSlotFile(written), derived, slotKey)
                    try {
                        check(reopened.contentEquals(encoded)) { "Key slot verification failed" }
                    } finally {
                        reopened.fill(0)
                    }
                }
            }
        } finally {
            encoded.fill(0)
        }
    }

    private fun parseKeyset(payload: KeyPayload): ContentKeyset =
        try {
            ContentKeyset.parse(payload.serializedKeyset)
        } catch (_: GeneralSecurityException) {
            throw VaultKeyException.SlotCorrupted()
        }

    private fun readSlotFile(file: File): ByteArray {
        if (file.length() > PinSlot.MAX_FILE_SIZE) throw VaultKeyException.SlotCorrupted()
        return file.readBytes()
    }

    private inline fun <T> keystoreCall(block: () -> T): T =
        try {
            block()
        } catch (_: GeneralSecurityException) {
            throw VaultKeyException.KeystoreFailure()
        } catch (_: java.security.ProviderException) {
            throw VaultKeyException.KeystoreFailure()
        }

    companion object {
        const val PIN_SLOT_FILE_NAME = "pin.slot"

        /** `noBackupFilesDir/vault/keys/` (ADR 0004). */
        fun defaultKeyDirectory(context: Context): File = File(File(context.noBackupFilesDir, "vault"), "keys")

        fun forApp(context: Context): VaultKeyManager =
            VaultKeyManager(defaultKeyDirectory(context), KeystoreSlotKeyStore())
    }
}
