package dev.myvault.core.crypto

import java.io.IOException

/**
 * Typed failures when reading a vault object (ADR 0002, ADR 0008).
 *
 * Messages are fixed and generic: they never carry object names, paths, key
 * material or library diagnostics, and no cause is attached for the same
 * reason. Extends [IOException] so the errors travel through stream and
 * channel APIs; an authentication failure is never reported as end of stream.
 */
sealed class VaultCryptoException(
    message: String,
) : IOException(message) {
    /** The data does not start with the `MVLT` magic. */
    class InvalidFormat : VaultCryptoException("Not a vault object")

    /** The envelope declares a format version this build cannot read. */
    class UnsupportedVersion(
        val formatVersion: Int,
    ) : VaultCryptoException("Unsupported vault object version")

    /** The envelope names a key that is not in the content keyset. */
    class KeyNotFound : VaultCryptoException("Vault object key not available")

    /**
     * Tag verification failed: corrupted, reordered, removed or truncated
     * segments, wrong key or wrong associated data. A cut inside the
     * ciphertext body is indistinguishable from tampering and lands here.
     */
    class AuthenticationFailed : VaultCryptoException("Vault object authentication failed")

    /** The data ends before the envelope or the Tink header is complete. */
    class Truncated : VaultCryptoException("Vault object is truncated")
}
