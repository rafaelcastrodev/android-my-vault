package dev.myvault.data.thumbnail

import androidx.annotation.WorkerThread
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.core.crypto.VaultObjectCipher
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.StorageException
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.domain.model.ThumbnailRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer

/**
 * How to decode: the image covers [widthPx]×[heightPx], never above
 * [ThumbnailLoader.MAX_DECODE_PX]; [hardware] allows a hardware bitmap.
 */
data class ThumbnailTarget(
    val widthPx: Int,
    val heightPx: Int,
    val hardware: Boolean = false,
)

/**
 * Decodes thumbnail plaintext ([length] bytes at the start of [bytes]) to an
 * image for [target]. Returns `null` when the bytes are not a decodable
 * image. Must not keep [bytes]: the caller wipes it when this returns.
 */
fun interface ThumbnailDecoder<T : Any> {
    @WorkerThread
    fun decode(
        bytes: ByteArray,
        length: Int,
        target: ThumbnailTarget,
    ): T?
}

/** Why a thumbnail is not shown; messages are fixed and carry no names (spec 2.5). */
sealed class ThumbnailUnavailableException(
    message: String,
) : IOException(message) {
    /** Locked, or the session changed during the load (D4): the result is discarded. */
    class Locked : ThumbnailUnavailableException("Vault is locked")

    /** Broken and could not be rebuilt (D6). */
    class Unrecoverable : ThumbnailUnavailableException("Thumbnail unavailable")

    /** A storage error that may go away (not a reason to rebuild). */
    class Transient : ThumbnailUnavailableException("Thumbnail storage error")
}

/**
 * Loads one thumbnail for the image loader (ADR 0013, D4–D6), off the main
 * thread:
 *
 * 1. Refuses while locked and remembers the session generation.
 * 2. Decrypts `thumbs/<name>` into one array of exactly the plaintext size,
 *    at most [MAX_THUMBNAIL_BYTES] (D5), decodes it and wipes the array.
 *    Plaintext never goes through okio buffers or the image library's
 *    decoders: the caller receives a decoded image.
 * 3. A missing object, failed authentication, undecodable bytes or no name
 *    asks [repairer] for a rebuilt thumbnail (D6) and loads that.
 * 4. If the vault locked meanwhile, the result is discarded.
 */
class ThumbnailLoader<T : Any>(
    private val session: VaultSession<*>,
    private val store: VaultObjectStore,
    private val repairer: ThumbnailRepairer,
    private val decoder: ThumbnailDecoder<T>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private sealed interface Attempt<out T> {
        class Loaded<T>(
            val image: T,
        ) : Attempt<T>

        /** Missing, corrupted or undecodable: rebuild it. */
        data object Broken : Attempt<Nothing>
    }

    /**
     * @throws ThumbnailUnavailableException when nothing can be shown.
     */
    suspend fun load(
        ref: ThumbnailRef,
        target: ThumbnailTarget,
    ): T =
        withContext(dispatcher) {
            val bounded =
                target.copy(
                    widthPx = target.widthPx.coerceIn(1, MAX_DECODE_PX),
                    heightPx = target.heightPx.coerceIn(1, MAX_DECODE_PX),
                )
            val generation = session.currentGeneration()
            val cipher = currentCipher()
            val first = ref.thumbnailName?.let { attempt(it, cipher, bounded) } ?: Attempt.Broken
            val image =
                when (first) {
                    is Attempt.Loaded -> {
                        first.image
                    }

                    Attempt.Broken -> {
                        val rebuilt = repairer.repair(ref.itemId, ref.thumbnailName)
                        ensureSession(generation)
                        if (rebuilt == null) throw ThumbnailUnavailableException.Unrecoverable()
                        when (val second = attempt(rebuilt, currentCipher(), bounded)) {
                            is Attempt.Loaded -> second.image
                            Attempt.Broken -> throw ThumbnailUnavailableException.Unrecoverable()
                        }
                    }
                }
            ensureSession(generation)
            image
        }

    private fun currentCipher(): VaultObjectCipher =
        session.withKeys { it.objectCipher } ?: throw ThumbnailUnavailableException.Locked()

    private fun ensureSession(generation: Long) {
        if (session.currentGeneration() != generation || !session.isUnlocked.value) {
            throw ThumbnailUnavailableException.Locked()
        }
    }

    private fun attempt(
        name: String,
        cipher: VaultObjectCipher,
        target: ThumbnailTarget,
    ): Attempt<T> {
        if (!VaultStorageLayout.isValidName(name)) return Attempt.Broken
        try {
            store.openSeekableChannel(ObjectKind.THUMBNAIL, name, cipher).use { plaintext ->
                val length = plaintext.size()
                if (length <= 0 || length > MAX_THUMBNAIL_BYTES) return Attempt.Broken
                val bytes = ByteArray(length.toInt())
                try {
                    val buffer = ByteBuffer.wrap(bytes)
                    while (buffer.hasRemaining()) {
                        if (plaintext.read(buffer) < 0) return Attempt.Broken
                    }
                    val image = decoder.decode(bytes, bytes.size, target) ?: return Attempt.Broken
                    return Attempt.Loaded(image)
                } finally {
                    bytes.fill(0)
                }
            }
        } catch (_: StorageException.ObjectMissing) {
            return Attempt.Broken
        } catch (_: VaultCryptoException) {
            return Attempt.Broken
        } catch (_: IOException) {
            throw ThumbnailUnavailableException.Transient()
        }
    }

    companion object {
        /** Thumbnails are WebP at 512 px (ADR 0011, D1); anything larger is not a thumbnail. */
        const val MAX_THUMBNAIL_BYTES = 4 * 1024 * 1024

        /** Never decode above the stored size (D3). */
        const val MAX_DECODE_PX = 512
    }
}
