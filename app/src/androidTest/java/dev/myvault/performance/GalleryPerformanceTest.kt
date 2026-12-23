package dev.myvault.performance

import android.graphics.Bitmap
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.room3.useReaderConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.MainActivity
import dev.myvault.app.AppContainer
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.security.Pin
import dev.myvault.core.session.CreateResult
import dev.myvault.core.session.GateState
import dev.myvault.core.session.PinUnlockResult
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.feature.gallery.GalleryTags
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.VideoFixtures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Large library on the device (ADR 0020, D6). Opt-in (`-e vaultPerf on`).
 * Populates the debug vault with [ITEM_COUNT] real items (encrypted JPEG
 * content and WebP thumbnail each, ~5% videos, dates over three years), or
 * reuses one left by an earlier run, and measures the time from the unlock
 * result to the first tiles composed (criterion: ≤ 1 s).
 *
 * Frame timing is not measured here: under the Compose test rule, animations
 * (fling included) run on the test's main clock, so injected swipes do not
 * scroll. `docs/gallery-perf.sh` measures flings (`dumpsys gfxinfo`) and PSS
 * over lock/unlock cycles on the app launched normally, after this test left
 * the library in place with `-e vaultPerfKeep on`.
 *
 * Only counts, sizes and times go to logcat (tag `VaultGalleryPerf`).
 */
@RunWith(AndroidJUnit4::class)
class GalleryPerformanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()
    private val context = instrumentation.targetContext
    private lateinit var container: AppContainer

    private val library =
        object : ExternalResource() {
            override fun before() {
                assumeTrue(arguments.getString("vaultPerf") == "on")
                container = prepareLibrary()
                container.vaultAccess.lock()
            }

            override fun after() {
                if (arguments.getString("vaultPerf") == "on" && arguments.getString("vaultPerfKeep") != "on") {
                    VaultTestRule.reset()
                }
            }
        }
    private val composeRule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(library).around(composeRule)

    private fun countItems(container: AppContainer): Long =
        runBlocking {
            checkNotNull(container.session.databaseOrNull()).database.useReaderConnection { connection ->
                connection.usePrepared("SELECT COUNT(*) FROM media_items") { statement ->
                    statement.step()
                    statement.getLong(0)
                }
            }
        }

    /** Reuses a populated vault with the test PIN, or creates and populates a new one. */
    private fun prepareLibrary(): AppContainer {
        val existing = VaultTestRule.restartProcess()
        if (existing.vaultAccess.gateState.value == GateState.LOCKED) {
            val unlocked =
                runBlocking { existing.vaultAccess.unlockWithPin(Pin.of(VaultTestRule.PIN.toCharArray())) }
            if (unlocked == PinUnlockResult.Unlocked && countItems(existing) >= ITEM_COUNT) {
                Log.i(TAG, "reusing library items=${countItems(existing)}")
                return existing
            }
        }
        val fresh = VaultTestRule.reset()
        runBlocking {
            check(fresh.vaultAccess.createVault(Pin.of(VaultTestRule.PIN.toCharArray())) == CreateResult.Created)
            fresh.vaultAccess.finishSetup()
        }
        populate(fresh)
        return fresh
    }

    private fun populate(container: AppContainer) {
        val started = SystemClock.elapsedRealtime()
        val clip =
            VideoFixtures.writeNoiseMp4(File(context.noBackupFilesDir, "test-perf-clip.mp4"), 320, 240, 3, 800_000)
        val clipBytes = clip.file.readBytes()
        clip.file.delete()
        val cipher = checkNotNull(container.session.withKeys { it.objectCipher })
        val repository = RoomMediaRepository(checkNotNull(container.session.databaseOrNull()).database)
        val store = container.objectStore
        val next = AtomicInteger()
        val stored = AtomicLong()
        val newest = Instant.parse("2026-12-01T12:00:00Z")
        runBlocking {
            (0 until WORKERS)
                .map {
                    async(Dispatchers.Default) {
                        while (true) {
                            val index = next.getAndIncrement()
                            if (index >= ITEM_COUNT) break
                            val video = index % 20 == 7
                            val (content, thumbnail) = item(index, video, clipBytes)
                            val contentName =
                                store.reserve(ObjectKind.CONTENT).use { reservation ->
                                    store.write(reservation, cipher, content.size.toLong(), content.inputStream())
                                    reservation.name
                                }
                            val thumbnailName =
                                store.reserve(ObjectKind.THUMBNAIL).use { reservation ->
                                    store.write(reservation, cipher, thumbnail.size.toLong(), thumbnail.inputStream())
                                    reservation.name
                                }
                            stored.addAndGet(content.size.toLong() + thumbnail.size)
                            withContext(Dispatchers.IO) {
                                repository.add(
                                    NewMediaItem(
                                        folderId = null,
                                        objectName = contentName,
                                        thumbnailName = thumbnailName,
                                        // Videos share the clip bytes; the unique hash index allows NULL.
                                        contentSha256 = if (video) null else sha256(content),
                                        mimeType = if (video) "video/mp4" else "image/jpeg",
                                        kind = if (video) MediaKind.VIDEO else MediaKind.IMAGE,
                                        fileSize = content.size.toLong(),
                                        originalDate = newest.minus((index * 5L) % (3 * 365 * 24), ChronoUnit.HOURS),
                                        durationMs = if (video) clip.durationMs else null,
                                        width = if (video) 320 else PHOTO_WIDTH,
                                        height = if (video) 240 else PHOTO_HEIGHT,
                                        encryptionVersion = 1,
                                    ),
                                )
                            }
                        }
                    }
                }.awaitAll()
        }
        Log.i(
            TAG,
            "populated items=$ITEM_COUNT plaintextBytes=${stored.get()} " +
                "ms=${SystemClock.elapsedRealtime() - started}",
        )
    }

    /** Content (JPEG or the shared clip) and a 512 px WebP thumbnail, both derived from [index]. */
    private fun item(
        index: Int,
        video: Boolean,
        clip: ByteArray,
    ): Pair<ByteArray, ByteArray> {
        val random = Random(index)
        val block = 16
        val pixels = IntArray(PHOTO_WIDTH * PHOTO_HEIGHT)
        val base = random.nextInt() or 0xFF000000.toInt()
        for (by in 0 until PHOTO_HEIGHT / block) {
            for (bx in 0 until PHOTO_WIDTH / block) {
                val color = base xor (random.nextInt() and 0x003F3F3F)
                for (y in by * block until (by + 1) * block) {
                    val row = y * PHOTO_WIDTH
                    for (x in bx * block until (bx + 1) * block) pixels[row + x] = color
                }
            }
        }
        val bitmap = Bitmap.createBitmap(pixels, PHOTO_WIDTH, PHOTO_HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val content =
                if (video) {
                    clip
                } else {
                    ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
                }
            val small = Bitmap.createScaledBitmap(bitmap, 512, 384, true)
            val thumbnail =
                ByteArrayOutputStream()
                    .also { small.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it) }
                    .toByteArray()
            small.recycle()
            return content to thumbnail
        } finally {
            bitmap.recycle()
        }
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        java.security.MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)

    private fun tilesShown(): Boolean =
        composeRule
            .onAllNodes(hasTestTag(GalleryTags.GRID))
            .fetchSemanticsNodes()
            .isNotEmpty() &&
            composeRule
                .onAllNodes(hasTestTag(GalleryTags.MONTH_HEADER))
                .fetchSemanticsNodes()
                .isNotEmpty()

    /** Unlocks with the PIN and returns the ms from the unlock result to the first tiles on screen. */
    private fun unlockAndTimeTheGallery(): Long {
        assertEquals(
            PinUnlockResult.Unlocked,
            runBlocking { container.vaultAccess.unlockWithPin(Pin.of(VaultTestRule.PIN.toCharArray())) },
        )
        val unlockedAt = SystemClock.elapsedRealtime()
        composeRule.waitUntil(10_000) { tilesShown() }
        return SystemClock.elapsedRealtime() - unlockedAt
    }

    @Test
    fun largeLibraryShowsTheGalleryWithinOneSecondOfTheUnlock() {
        composeRule.waitUntil(10_000) { container.vaultAccess.gateState.value == GateState.LOCKED }
        val firstMs = unlockAndTimeTheGallery()
        val items = countItems(container)
        Log.i(TAG, "gallery items=$items firstMs=$firstMs pssKiB=${Debug.getPss()}")
        assertTrue("items $items", items >= ITEM_COUNT)
        assertTrue("gallery after unlock $firstMs ms", firstMs <= 1_000)
    }

    private companion object {
        const val TAG = "VaultGalleryPerf"
        const val ITEM_COUNT = 5_000
        const val WORKERS = 4
        const val PHOTO_WIDTH = 1600
        const val PHOTO_HEIGHT = 1200
    }
}
