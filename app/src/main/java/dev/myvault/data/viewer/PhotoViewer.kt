package dev.myvault.data.viewer

import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.data.media.SessionState
import dev.myvault.domain.model.MediaCursor
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.SortOrder
import dev.myvault.domain.repository.MediaRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.channels.SeekableByteChannel
import java.time.Instant

/** Private navigation state; never serialized or placed in saved state. */
data class PhotoRef(
    val id: String,
    val date: Instant,
) {
    val cursor: MediaCursor get() = MediaCursor(date, id)

    override fun toString(): String = "PhotoRef"
}

data class PhotoNeighbors(
    val previous: PhotoRef?,
    val next: PhotoRef?,
) {
    override fun toString(): String = "PhotoNeighbors"
}

interface PhotoViewer<T : Any> {
    val sessionStates: Flow<SessionState>

    fun generation(): Long

    fun isOpen(generation: Long): Boolean

    /** The photos next to [ref] inside [scope] (ADR 0017, D4). */
    suspend fun neighbors(
        ref: PhotoRef,
        order: SortOrder,
        scope: MediaScope,
        generation: Long,
    ): PhotoNeighbors

    suspend fun load(
        ref: PhotoRef,
        generation: Long,
    ): T
}

interface PhotoDecoder<T : Any> {
    fun decode(
        channel: SeekableByteChannel,
        canRead: () -> Boolean,
    ): T

    /** Only for images that have never reached the UI. Published images are released through GC. */
    fun discard(image: T)
}

/** One active decode globally, no full-photo cache and no prefetch (ADR 0015 D2). */
class SessionPhotoViewer<H : AutoCloseable, T : Any>(
    private val session: VaultSession<H>,
    private val mediaOf: (H) -> MediaRepository,
    private val store: VaultObjectStore,
    private val decoder: PhotoDecoder<T>,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PhotoViewer<T> {
    private val decoding = Mutex()
    override val sessionStates: Flow<SessionState> =
        combine(session.generations, session.isUnlocked) { generation, unlocked -> SessionState(generation, unlocked) }

    override fun generation(): Long = session.currentGeneration()

    override fun isOpen(generation: Long): Boolean =
        session.currentGeneration() == generation && session.isUnlocked.value

    private fun media(generation: Long): MediaRepository {
        check(isOpen(generation))
        return mediaOf(checkNotNull(session.databaseOrNull()))
    }

    override suspend fun neighbors(
        ref: PhotoRef,
        order: SortOrder,
        scope: MediaScope,
        generation: Long,
    ): PhotoNeighbors =
        withContext(dispatcher) {
            val repository = media(generation)
            val reverse = if (order == SortOrder.NEWEST_FIRST) SortOrder.OLDEST_FIRST else SortOrder.NEWEST_FIRST
            val previous = repository.photoNeighbor(reverse, ref.cursor, scope)?.let { PhotoRef(it.id, it.sortDate) }
            val next = repository.photoNeighbor(order, ref.cursor, scope)?.let { PhotoRef(it.id, it.sortDate) }
            check(isOpen(generation))
            PhotoNeighbors(previous, next)
        }

    override suspend fun load(
        ref: PhotoRef,
        generation: Long,
    ): T {
        var owned: T? = null
        try {
            val result =
                withContext(dispatcher) {
                    decoding.withLock {
                        val item = checkNotNull(media(generation).get(ref.id))
                        check(item.kind == MediaKind.IMAGE && item.status == MediaStatus.READY)
                        val cipher = checkNotNull(session.withKeys { it.objectCipher })
                        check(isOpen(generation))
                        store.openSeekableChannel(ObjectKind.CONTENT, item.objectName, cipher).use { channel ->
                            coroutineScope {
                                // Closing the channel interrupts reads even while a native decoder is busy.
                                val cancellation =
                                    launch(start = CoroutineStart.UNDISPATCHED) {
                                        try {
                                            awaitCancellation()
                                        } finally {
                                            channel.close()
                                        }
                                    }
                                try {
                                    val job = coroutineContext
                                    decoder
                                        .decode(channel) {
                                            job[kotlinx.coroutines.Job]?.isActive == true &&
                                                isOpen(generation)
                                        }.also {
                                            owned = it
                                            ensureActive()
                                            check(isOpen(generation))
                                        }
                                } finally {
                                    cancellation.cancel()
                                }
                            }
                        }
                    }
                }
            check(isOpen(generation))
            return result.also { owned = null }
        } finally {
            owned?.let(decoder::discard)
        }
    }
}
