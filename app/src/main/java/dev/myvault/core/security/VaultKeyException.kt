package dev.myvault.core.security

/**
 * Typed failures of the key slots (ADR 0003, ADR 0008). Messages are fixed
 * and generic; no cause is attached, so no path, PIN, key material or
 * provider diagnostic can reach a log through them.
 */
sealed class VaultKeyException(
    message: String,
) : Exception(message) {
    /** No PIN slot exists yet (first access). */
    class NotInitialized : VaultKeyException("Vault not initialized")

    /** A PIN slot already exists; creating another would orphan the vault. */
    class AlreadyInitialized : VaultKeyException("Vault already initialized")

    /** The PIN did not open the inner layer of the slot. */
    class InvalidPin : VaultKeyException("Invalid PIN")

    /** The slot file is malformed, tampered with, or not sealed by this device's key. */
    class SlotCorrupted : VaultKeyException("Key slot cannot be read")

    /** The slot file declares a version this build cannot read. */
    class UnsupportedSlotVersion(
        val slotVersion: Int,
    ) : VaultKeyException("Unsupported key slot version")

    /** The Keystore key `K_pin` no longer exists: the vault is permanently unreadable. */
    class KeyUnavailable : VaultKeyException("Protection key not available")

    /**
     * The Keystore refused the operation (for example while the device is
     * locked, `setUnlockedDeviceRequired`). May succeed later.
     */
    class KeystoreFailure : VaultKeyException("Protection key operation failed")
}
