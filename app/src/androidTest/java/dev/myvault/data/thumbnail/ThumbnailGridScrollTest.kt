package dev.myvault.data.thumbnail

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.os.storage.StorageManager
import android.util.Log
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.designsystem.component.VaultThumbnail
import dev.myvault.core.designsystem.component.VaultThumbnailTags
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.domain.model.ThumbnailRef
import dev.myvault.domain.model.thumbnail
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * ADR 0013, D8: scrolling a grid built only for this test over ~200 real
 * encrypted thumbnails (the gallery grid itself is M9). Checks that every
 * decryption and decode runs off the main thread, that the memory cache
 * never exceeds its bound, and that a small bound evicts and reloads.
 */
@RunWith(AndroidJUnit4::class)
class ThumbnailGridScrollTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val compose = createComposeRule()

    @get:Rule
    val rules: TestRule = RuleChain.outerRule(vault).around(compose)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val decodes = AtomicInteger()
    private val mainThreadDecodes = AtomicInteger()
    private val composedItems: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private lateinit var refs: List<ThumbnailRef>

    @Before
    fun setUp() {
        refs = createItems(ITEM_COUNT)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    /** Thumbnails stored through the real store (encrypted, validated); rows in the real database. */
    private fun createItems(count: Int): List<ThumbnailRef> {
        val container = vault.container
        val cipher = checkNotNull(container.session.withKeys { it.objectCipher })
        val media = RoomMediaRepository(checkNotNull(container.session.databaseOrNull()).database)
        val random = SecureRandom()
        return runBlocking {
            (0 until count).map { index ->
                val webp = webp(index)
                val thumbnailName =
                    container.objectStore.reserve(ObjectKind.THUMBNAIL).use { reservation ->
                        container.objectStore.write(reservation, cipher, webp.size.toLong()) { it.write(webp) }.name
                    }
                val objectName = container.objectStore.reserve(ObjectKind.CONTENT).use { it.name }
                media
                    .add(
                        NewMediaItem(
                            folderId = null,
                            objectName = objectName,
                            thumbnailName = thumbnailName,
                            contentSha256 = ByteArray(32).also(random::nextBytes),
                            mimeType = "image/webp",
                            kind = MediaKind.IMAGE,
                            fileSize = webp.size.toLong(),
                            originalDate = null,
                            durationMs = null,
                            width = 512,
                            height = 384,
                            encryptionVersion = 1,
                        ),
                    ).thumbnail
            }
        }
    }

    /** A 512×384 WebP with the index drawn on it, like the thumbnails made at import. */
    private fun webp(index: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(512, 384, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.HSVToColor(floatArrayOf((index * 37 % 360).toFloat(), 0.6f, 0.8f)))
            drawText(
                index.toString(),
                40f,
                200f,
                Paint().apply {
                    color = Color.WHITE
                    textSize = 120f
                },
            )
        }
        return ByteArrayOutputStream().use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, out))
            bitmap.recycle()
            out.toByteArray()
        }
    }

    /** A loader over the real session and store whose decoder records the thread it runs on. */
    private fun loader(memoryCacheBytes: Long): VaultImageLoader {
        val container = vault.container
        val repair =
            ThumbnailRepair(
                session = container.session,
                mediaOf = { RoomMediaRepository(it.database) },
                store = container.objectStore,
                renderer = EncryptedThumbnailRenderer(context.getSystemService(StorageManager::class.java)),
            )
        val thumbnailLoader =
            ThumbnailLoader(
                session = container.session,
                store = container.objectStore,
                repairer = repair,
                decoder = { bytes, length, target ->
                    decodes.incrementAndGet()
                    if (Looper.myLooper() == Looper.getMainLooper()) mainThreadDecodes.incrementAndGet()
                    BitmapThumbnailDecoder.decode(bytes, length, target)
                },
            )
        return VaultImageLoader(context, container.session, thumbnailLoader, scope, memoryCacheBytes)
    }

    private fun showGrid(images: VaultImageLoader) {
        compose.setContent {
            LazyVerticalGrid(columns = GridCells.Fixed(COLUMNS), modifier = Modifier.testTag(GRID)) {
                items(refs, key = { it.itemId }) { ref ->
                    composedItems += ref.itemId
                    VaultThumbnail(
                        model = ref,
                        imageLoader = images.imageLoader,
                        contentDescription = null,
                        modifier = Modifier.aspectRatio(1f),
                    )
                }
            }
        }
    }

    /** Every composed slot shows its image: none loading, none failed. */
    private fun awaitVisibleLoaded() {
        compose.waitUntil(LOAD_TIMEOUT_MS) {
            compose.onAllNodesWithTag(VaultThumbnailTags.PENDING).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(compose.onAllNodesWithTag(VaultThumbnailTags.ERROR).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag(VaultThumbnailTags.LOADED).fetchSemanticsNodes().isNotEmpty())
    }

    /** Scrolls to the end in steps and back, sampling the cache size the whole time. */
    private fun scrollThroughAndBack(images: VaultImageLoader): Long {
        val peak = AtomicLong()
        val sampling = AtomicBoolean(true)
        val sampler =
            thread(name = "cache-sampler") {
                while (sampling.get()) {
                    peak.accumulateAndGet(images.memoryCacheSize, ::maxOf)
                    Thread.sleep(2)
                }
            }
        try {
            awaitVisibleLoaded()
            val indexes = (0 until ITEM_COUNT step STEP) + (ITEM_COUNT - 1) + (ITEM_COUNT - 1 downTo 0 step STEP) + 0
            indexes.forEach { index ->
                compose.onNodeWithTag(GRID).performScrollToIndex(index)
                awaitVisibleLoaded()
                peak.accumulateAndGet(images.memoryCacheSize, ::maxOf)
            }
        } finally {
            sampling.set(false)
            sampler.join()
        }
        return peak.get()
    }

    @Test
    fun scrollingDecodesOffTheMainThreadWithinTheCacheBound() {
        val images = loader(VaultImageLoader.memoryCacheBytes(context))
        showGrid(images)
        val started = System.nanoTime()

        val peak = scrollThroughAndBack(images)

        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        Log.i(
            TAG,
            "items=$ITEM_COUNT decodes=${decodes.get()} peakCache=$peak max=${images.memoryCacheBytes} ms=$elapsedMs",
        )
        assertEquals("no decryption or decode on the main thread", 0, mainThreadDecodes.get())
        assertEquals("every item was composed and loaded", ITEM_COUNT, composedItems.size)
        assertTrue("decodes ${decodes.get()}", decodes.get() >= ITEM_COUNT)
        assertTrue("peak $peak > ${images.memoryCacheBytes}", peak <= images.memoryCacheBytes)
        assertTrue(peak > 0)
    }

    @Test
    fun smallCacheEvictsAndReloadsWithoutExceedingItsBound() {
        val bound = 2L * 1024 * 1024
        val images = loader(bound)
        showGrid(images)

        val peak = scrollThroughAndBack(images)

        Log.i(TAG, "small cache: decodes=${decodes.get()} peakCache=$peak bound=$bound")
        assertEquals(0, mainThreadDecodes.get())
        assertTrue("peak $peak > $bound", peak <= bound)
        assertTrue("items scrolled back into view were decoded again", decodes.get() > ITEM_COUNT)
    }

    private companion object {
        const val TAG = "VaultThumbnailGrid"
        const val GRID = "test_thumbnail_grid"
        const val ITEM_COUNT = 200
        const val COLUMNS = 4
        const val STEP = 12
        const val LOAD_TIMEOUT_MS = 15_000L
    }
}
