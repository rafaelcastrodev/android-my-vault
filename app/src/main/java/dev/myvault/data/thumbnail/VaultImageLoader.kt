package dev.myvault.data.thumbnail

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.annotation.WorkerThread
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.intercept.Interceptor
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.request.bitmapConfig
import coil3.serviceLoaderEnabled
import coil3.size.pxOrElse
import dev.myvault.core.session.VaultSession
import dev.myvault.domain.model.ThumbnailRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The application's only image loader (ADR 0013, D1–D5), passed explicitly
 * to the screens. Built from `coil-core` alone: no singleton, no network,
 * no service-loaded components, no disk cache (the encrypted `thumbs/` is
 * the persistent cache), no logger.
 *
 * - Memory cache (D3): [memoryCacheBytes] of strong references only, cleared
 *   at every lock (D4) and on [onTrimMemory].
 * - Only [ThumbnailRef] data is accepted; anything else fails before any
 *   fetcher or decoder runs.
 * - Requests are refused while locked; a result whose session ended before
 *   it was delivered is dropped from the cache and replaced by an error, and
 *   cache keys carry the session generation, so an earlier session's entry
 *   is never served (D4).
 */
class VaultImageLoader(
    context: Context,
    private val session: VaultSession<*>,
    loader: ThumbnailLoader<Bitmap>,
    scope: CoroutineScope,
    val memoryCacheBytes: Long = memoryCacheBytes(context),
) {
    private val memoryCache: MemoryCache =
        MemoryCache
            .Builder()
            .maxSizeBytes(memoryCacheBytes)
            .strongReferencesEnabled(true)
            .weakReferencesEnabled(false)
            .build()

    val imageLoader: ImageLoader =
        ImageLoader
            .Builder(context.applicationContext)
            .memoryCache { memoryCache }
            .diskCache(null)
            .diskCachePolicy(CachePolicy.DISABLED)
            .networkCachePolicy(CachePolicy.DISABLED)
            .serviceLoaderEnabled(false)
            .logger(null)
            .fetcherCoroutineContext(Dispatchers.IO)
            .decoderCoroutineContext(Dispatchers.IO)
            .components {
                add(SessionInterceptor(session, memoryCache))
                add(ThumbnailKeyer(session), ThumbnailRef::class)
                add(ThumbnailFetcher.Factory(loader), ThumbnailRef::class)
            }.build()

    init {
        // Every lock increments the generation (VaultSession.lock).
        scope.launch { session.generations.drop(1).collect { clearMemory() } }
    }

    /** Bytes held by the memory cache now. */
    val memoryCacheSize: Long get() = memoryCache.size

    fun clearMemory() = memoryCache.clear()

    /**
     * Drops the decoded thumbnails of deleted items (ADR 0018, D5), whatever
     * the size or generation they were cached under.
     */
    fun evict(itemIds: Set<String>) {
        if (itemIds.isEmpty()) return
        memoryCache.keys
            .filter { ThumbnailKeyer.itemIdOf(it.key) in itemIds }
            .forEach(memoryCache::remove)
    }

    /** Any trim signal drops every decoded thumbnail (D3); they are rebuilt from `thumbs/` on demand. */
    fun onTrimMemory() = clearMemory()

    companion object {
        /** D3: 15% of the memory class, at most 48 MiB. */
        const val MEMORY_CACHE_PERCENT = 0.15
        const val MEMORY_CACHE_CAP_BYTES = 48L * 1024 * 1024

        fun memoryCacheBytes(memoryClassMiB: Int): Long =
            min((memoryClassMiB * 1024L * 1024 * MEMORY_CACHE_PERCENT).toLong(), MEMORY_CACHE_CAP_BYTES)

        fun memoryCacheBytes(context: Context): Long =
            memoryCacheBytes(context.getSystemService(ActivityManager::class.java).memoryClass)
    }
}

/** Fixed messages without names (spec 2.5). */
private class RejectedRequestException : IllegalStateException("Request refused")

private class SessionInterceptor(
    private val session: VaultSession<*>,
    private val memoryCache: MemoryCache,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        if (request.data !is ThumbnailRef) return ErrorResult(null, request, RejectedRequestException())
        val generation = session.currentGeneration()
        if (!session.isUnlocked.value) return ErrorResult(null, request, ThumbnailUnavailableException.Locked())
        val result = chain.proceed()
        if (session.currentGeneration() == generation && session.isUnlocked.value) return result
        // Locked while loading: the lock's own clear may already have run, so drop the entry here too.
        (result as? SuccessResult)?.memoryCacheKey?.let(memoryCache::remove)
        return ErrorResult(null, request, ThumbnailUnavailableException.Locked())
    }
}

internal class ThumbnailKeyer(
    private val session: VaultSession<*>,
) : Keyer<ThumbnailRef> {
    override fun key(
        data: ThumbnailRef,
        options: Options,
    ): String = "$PREFIX:${session.currentGeneration()}:${data.itemId}:${data.thumbnailName}"

    companion object {
        private const val PREFIX = "thumbnail"

        /** The item id of a key made by [key]; `null` for any other key. */
        fun itemIdOf(key: String): String? {
            val parts = key.split(':')
            return if (parts.size == 4 && parts[0] == PREFIX) parts[2] else null
        }
    }
}

private class ThumbnailFetcher(
    private val ref: ThumbnailRef,
    private val options: Options,
    private val loader: ThumbnailLoader<Bitmap>,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val bitmap = loader.load(ref, target(options))
        return ImageFetchResult(image = bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    class Factory(
        private val loader: ThumbnailLoader<Bitmap>,
    ) : Fetcher.Factory<ThumbnailRef> {
        override fun create(
            data: ThumbnailRef,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher = ThumbnailFetcher(data, options, loader)
    }

    private fun target(options: Options): ThumbnailTarget {
        val max = ThumbnailLoader.MAX_DECODE_PX
        return ThumbnailTarget(
            widthPx = options.size.width.pxOrElse { max },
            heightPx = options.size.height.pxOrElse { max },
            hardware = options.bitmapConfig == Bitmap.Config.HARDWARE,
        )
    }
}

/**
 * D5: [ImageDecoder] over the plaintext array, scaled down so the image
 * covers the requested box (never up). Hardware bitmaps are allowed when the
 * request allows them.
 */
object BitmapThumbnailDecoder : ThumbnailDecoder<Bitmap> {
    @WorkerThread
    override fun decode(
        bytes: ByteArray,
        length: Int,
        target: ThumbnailTarget,
    ): Bitmap? =
        try {
            ImageDecoder.decodeBitmap(
                ImageDecoder.createSource(ByteBuffer.wrap(bytes, 0, length)),
            ) { decoder, info, _ ->
                decoder.allocator =
                    if (target.hardware) ImageDecoder.ALLOCATOR_DEFAULT else ImageDecoder.ALLOCATOR_SOFTWARE
                val width = info.size.width
                val height = info.size.height
                val scale = min(1.0, max(target.widthPx.toDouble() / width, target.heightPx.toDouble() / height))
                if (scale < 1.0) {
                    decoder.setTargetSize(
                        (width * scale).roundToInt().coerceAtLeast(1),
                        (height * scale).roundToInt().coerceAtLeast(1),
                    )
                }
            }
        } catch (_: ImageDecoder.DecodeException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
}
