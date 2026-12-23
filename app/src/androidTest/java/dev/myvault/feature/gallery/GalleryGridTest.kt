package dev.myvault.feature.gallery

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.room3.withWriteTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import dev.myvault.core.database.entity.MediaItemEntity
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.core.designsystem.component.VaultThumbnailTags
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.model.ThumbnailRef
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset
import java.util.Collections
import java.util.UUID

/**
 * The gallery grid over the real session database (SQLCipher) filled with a
 * synthetic, metadata-only library. Thumbnails come from a test image loader
 * (ADR 0014, risks): there are no encrypted objects behind these rows.
 */
@RunWith(AndroidJUnit4::class)
class GalleryGridTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val compose = createComposeRule()

    @get:Rule
    val rules: TestRule = RuleChain.outerRule(vault).around(compose)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ViewModelStore()
    private val requested: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private lateinit var items: LazyPagingItems<GalleryEntry>

    @After
    fun tearDown() = store.clear()

    /** Answers with a small bitmap and records which item was asked for. */
    private inner class TestFetcher(
        private val ref: ThumbnailRef,
    ) : Fetcher {
        override suspend fun fetch(): FetchResult {
            requested += ref.itemId
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            return ImageFetchResult(bitmap.asImage(), isSampled = false, dataSource = DataSource.MEMORY)
        }
    }

    private val testLoader: ImageLoader by lazy {
        val factory =
            object : Fetcher.Factory<ThumbnailRef> {
                override fun create(
                    data: ThumbnailRef,
                    options: Options,
                    imageLoader: ImageLoader,
                ): Fetcher = TestFetcher(data)
            }
        ImageLoader
            .Builder(context)
            .diskCache(null)
            .components { add(factory, ThumbnailRef::class) }
            .build()
    }

    private val database get() = checkNotNull(vault.container.session.databaseOrNull()).database

    private fun insert(rows: List<MediaItemEntity>) =
        runBlocking { database.withWriteTransaction { rows.forEach { database.mediaItemDao().insert(it) } } }

    private fun row(
        index: Int,
        date: Instant,
        kind: MediaKind = MediaKind.IMAGE,
        durationMs: Long? = null,
        status: MediaStatus = MediaStatus.READY,
        id: String = UUID.randomUUID().toString(),
    ) = MediaItemEntity(
        id = id,
        folderId = null,
        objectName = "%032x".format(index),
        thumbnailName = "%032x".format(1_000_000 + index),
        mimeType = if (kind == MediaKind.VIDEO) "video/mp4" else "image/jpeg",
        mediaKind = kind,
        fileSize = 1,
        originalDate = date,
        importedAt = date,
        sortDate = date,
        durationMs = durationMs,
        width = null,
        height = null,
        encryptionVersion = 1,
        status = status,
        contentSha256 = null,
    )

    private fun showGallery() {
        val viewModel =
            ViewModelProvider.create(
                store,
                viewModelFactory {
                    initializer {
                        GalleryViewModel(
                            vault.container.mediaLibrary,
                            GalleryOrderStore(),
                            vault.container.mediaDeleter,
                            vault.container.exporter,
                        ) { ZoneOffset.UTC }
                    }
                },
            )[GalleryViewModel::class]
        compose.setContent {
            VaultTheme {
                items = viewModel.entries.collectAsLazyPagingItems()
                val order by viewModel.order.collectAsState()
                GalleryScreen(
                    entries = items,
                    order = order,
                    imageLoader = testLoader,
                    onLock = {},
                    onToggleOrder = viewModel::toggleOrder,
                    onImport = {},
                    zone = ZoneOffset.UTC,
                )
            }
        }
    }

    private fun mediaIds(): List<String> =
        items.itemSnapshotList.items
            .filterIsInstance<GalleryEntry.Media>()
            .map { it.media.id }

    private fun awaitFirstPage() {
        compose.waitUntil(LOAD_TIMEOUT_MS) {
            items.loadState.refresh is LoadState.NotLoading && items.itemCount > 0
        }
    }

    @Test
    fun emptyLibraryShowsTheEmptyState() {
        showGallery()

        compose.waitUntil(LOAD_TIMEOUT_MS) {
            compose.onAllNodesWithTag(StatusStateTags.EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(GalleryTags.GRID).assertDoesNotExist()
    }

    @Test
    fun scrollingToTheEndLoadsPagesOnDemandWithoutRepeats() {
        val newest = Instant.parse("2026-12-18T12:00:00Z")
        // One item every 8 hours: about 22 months, so month headers appear along the way.
        val rows = (0 until LIBRARY).map { row(it, newest.minusSeconds(it * 8 * 3_600L)) }
        insert(rows)
        val expectedNewestFirst = rows.map { it.id }
        showGallery()
        awaitFirstPage()

        // The refresh loads 40; with prefetchDistance 40 (D3) the visible tiles are within 40 of the end,
        // so exactly one more page follows at once, and nothing else until the grid scrolls.
        compose.waitUntil(LOAD_TIMEOUT_MS) { items.loadState.append !is LoadState.Loading }
        compose.waitForIdle()
        val initial = mediaIds().size
        Thread.sleep(1_000)
        compose.waitForIdle()
        Log.i(TAG, "held after the first screen: $initial")
        assertTrue("initial $initial", initial in 40..80)
        assertEquals("no load without scrolling", initial, mediaIds().size)
        assertTrue(compose.onAllNodesWithTag(GalleryTags.MONTH_HEADER).fetchSemanticsNodes().isNotEmpty())

        val seen = LinkedHashSet<String>()
        var maxHeld = 0
        val started = System.nanoTime()
        var steps = 0
        while (true) {
            val ids = mediaIds()
            assertEquals("no repeated item in the loaded window", ids.size, ids.toSet().size)
            seen += ids
            maxHeld = maxOf(maxHeld, ids.size)
            val append = items.loadState.append
            if (append is LoadState.NotLoading && append.endOfPaginationReached &&
                ids.lastOrNull() == expectedNewestFirst.last()
            ) {
                break
            }
            compose.onNodeWithTag(GalleryTags.GRID).performScrollToIndex(items.itemCount - 1)
            compose.waitUntil(LOAD_TIMEOUT_MS) { items.loadState.append !is LoadState.Loading }
            compose.waitForIdle()
            steps++
            assertTrue("too many steps", steps < LIBRARY)
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        Log.i(TAG, "library=$LIBRARY steps=$steps maxHeld=$maxHeld ms=$elapsedMs requested=${requested.size}")

        assertEquals("every item was loaded once the end was reached", LIBRARY, seen.size)
        assertEquals(expectedNewestFirst, seen.toList())
        assertTrue("pages are dropped: held $maxHeld", maxHeld <= GalleryViewModel.PAGING_CONFIG.maxSize)
        assertTrue("only tiles near the viewport asked for a thumbnail", requested.size < LIBRARY)
    }

    @Test
    fun tilesShowKindDurationAndBrokenState() {
        val photoId = "00000000-0000-4000-8000-000000000001"
        val videoId = "00000000-0000-4000-8000-000000000002"
        val brokenId = "00000000-0000-4000-8000-000000000003"
        insert(
            listOf(
                row(1, Instant.parse("2026-12-18T14:30:00Z"), id = photoId),
                row(2, Instant.parse("2026-12-17T09:05:00Z"), MediaKind.VIDEO, durationMs = 42_000, id = videoId),
                row(3, Instant.parse("2026-11-03T20:00:00Z"), status = MediaStatus.ERROR, id = brokenId),
            ),
        )
        showGallery()
        awaitFirstPage()
        compose.waitUntil(LOAD_TIMEOUT_MS) {
            compose.onAllNodesWithTag(VaultThumbnailTags.LOADED, useUnmergedTree = true).fetchSemanticsNodes().size == 2
        }

        compose
            .onNodeWithTag(GalleryTags.media(photoId))
            .assertContentDescriptionEquals(
                "Foto, ${GalleryFormat.fullDate(Instant.parse("2026-12-18T14:30:00Z"), ZoneOffset.UTC)}",
            )
        compose
            .onNodeWithTag(GalleryTags.media(videoId))
            .assertContentDescriptionEquals(
                "Vídeo, 0:42, ${GalleryFormat.fullDate(Instant.parse("2026-12-17T09:05:00Z"), ZoneOffset.UTC)}",
            )
        compose
            .onNodeWithTag(GalleryTags.media(brokenId))
            .assertContentDescriptionEquals(
                "Foto indisponível, ${GalleryFormat.fullDate(Instant.parse("2026-11-03T20:00:00Z"), ZoneOffset.UTC)}",
            )
        val badges =
            compose
                .onAllNodes(
                    hasTestTag(GalleryTags.VIDEO_BADGE),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals(1, badges.size)
        compose
            .onAllNodes(
                hasTestTag(GalleryTags.VIDEO_BADGE) and hasAnyAncestor(hasTestTag(GalleryTags.media(videoId))),
                useUnmergedTree = true,
            ).assertCountEquals(1)
        compose
            .onAllNodes(
                hasTestTag(GalleryTags.BROKEN) and hasAnyAncestor(hasTestTag(GalleryTags.media(brokenId))),
                useUnmergedTree = true,
            ).assertCountEquals(1)
        assertFalse("a broken item does not ask the loader", brokenId in requested)
        assertEquals(setOf(photoId, videoId), requested.toSet())
        assertEquals(
            2,
            compose.onAllNodesWithTag(GalleryTags.MONTH_HEADER, useUnmergedTree = true).fetchSemanticsNodes().size,
        )
    }

    @Test
    fun theOrderToggleShowsTheOldestFirst() {
        val rows = (0 until 100).map { row(it, Instant.parse("2026-12-18T12:00:00Z").minusSeconds(it * 3_600L)) }
        insert(rows)
        showGallery()
        awaitFirstPage()
        assertEquals(rows.first().id, mediaIds().first())

        compose.onNodeWithTag(GalleryTags.ORDER).performClick()

        compose.waitUntil(LOAD_TIMEOUT_MS) { mediaIds().firstOrNull() == rows.last().id }
        assertEquals(rows.reversed().take(40).map { it.id }, mediaIds().take(40))
    }

    private companion object {
        const val TAG = "VaultGalleryGrid"
        const val LIBRARY = 2_000
        const val LOAD_TIMEOUT_MS = 15_000L
    }
}
