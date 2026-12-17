package dev.myvault.core.storage

import java.io.IOException

/**
 * Typed failures of the private object store (ADR 0010).
 *
 * Messages are fixed and no cause is attached: platform I/O errors carry
 * file paths, which reveal physical object names (spec 2.5). Integrity
 * errors while reading an object surface as `VaultCryptoException`, not here.
 */
sealed class StorageException(
    message: String,
) : IOException(message) {
    /** Not enough free space, checked before writing (D2) or reported by the file system (ENOSPC). */
    class StorageFull : StorageException("Not enough storage space")

    /** The object file does not exist. */
    class ObjectMissing : StorageException("Vault object is missing")

    /** The written temporary did not decrypt to the same SHA-256 and size (D1). */
    class ValidationFailed : StorageException("Vault object validation failed")

    /** Any other file-system error in the vault directories. */
    class Io : StorageException("Vault storage error")
}
