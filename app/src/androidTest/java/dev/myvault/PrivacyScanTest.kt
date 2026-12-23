package dev.myvault

import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.designsystem.component.StatusStateTags
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.data.media.ImportState
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.data.media.StartResult
import dev.myvault.feature.gallery.GalleryTags
import dev.myvault.feature.video.PlayerTags
import dev.myvault.feature.viewer.ViewerTags
import dev.myvault.testing.MediaFixtures
import dev.myvault.testing.VaultTestRule
import dev.myvault.testing.VideoFixtures
import dev.myvault.testing.waitForTag
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * M14 privacy sweep on the device (ADR 0019): after importing a photo and a
 * video, opening the photo in the viewer and playing the video, no file of
 * the app (data directory, caches, external app directories) holds bytes of
 * either original, every new file lives in the vault's object/thumbnail
 * directories or is the encrypted database, `tmp/` is empty and nothing was
 * contributed to MediaStore, pending items included. The only code that
 * writes there is the export (ADR 0021), which this test never asks for.
 */
@RunWith(AndroidJUnit4::class)
class PrivacyScanTest {
    private val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(vault).around(compose)

    private val context get() = compose.activity
    private var sources: File? = null

    @After
    fun tearDown() {
        sources?.deleteRecursively()
    }

    private fun roots(): List<File> =
        (
            listOfNotNull(context.dataDir, context.externalCacheDir) +
                context.getExternalFilesDirs(null).filterNotNull() +
                context.externalCacheDirs.filterNotNull() +
                context.obbDirs.filterNotNull()
        ).distinct()

    private fun allFiles(): Set<String> =
        roots()
            .flatMap { root ->
                root
                    .walkTopDown()
                    .filter { it.isFile }
                    .map { it.canonicalPath }
                    .toList()
            }.toSet()

    private fun import(file: File) {
        val importer = vault.container.importer
        val token = checkNotNull(importer.selectionToken())
        assertEquals(StartResult.STARTED, importer.start(Uri.fromFile(file).toString(), token))
        runBlocking { withTimeout(120_000) { importer.state.first { it is ImportState.Finished } } }
        importer.dismissResult()
    }

    private fun idOf(file: File): String =
        runBlocking {
            val database = checkNotNull(vault.container.session.databaseOrNull()).database
            checkNotNull(RoomMediaRepository(database).findByContentSha256(MediaFixtures.sha256(file))).id
        }

    /** 48-byte windows at several offsets past the container headers. */
    private fun needles(file: File): List<ByteArray> {
        val bytes = file.readBytes()
        return listOf(0.2, 0.4, 0.6, 0.8).map { fraction ->
            val start = (bytes.size * fraction).toInt()
            bytes.copyOfRange(start, start + 48)
        }
    }

    private fun anyViewKeepsScreenOn(view: View): Boolean =
        view.keepScreenOn ||
            (view is ViewGroup && (0 until view.childCount).any { anyViewKeepsScreenOn(view.getChildAt(it)) })

    private fun back() = compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

    private fun File.containsAny(needles: List<ByteArray>): Boolean {
        val window = needles.maxOf { it.size }
        val buffer = ByteArray(1 shl 16)
        var carry = ByteArray(0)
        inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) return false
                val chunk = carry + buffer.copyOf(read)
                if (needles.any { chunk.indexOf(it) >= 0 }) return true
                carry = chunk.copyOfRange(maxOf(0, chunk.size - window + 1), chunk.size)
            }
        }
    }

    private fun ByteArray.indexOf(needle: ByteArray): Int {
        outer@ for (start in 0..size - needle.size) {
            for (offset in needle.indices) if (this[start + offset] != needle[offset]) continue@outer
            return start
        }
        return -1
    }

    /** Items of this app in MediaStore; [pending] says how `IS_PENDING` rows are matched. */
    private fun contributed(pending: Int): Int {
        val query = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, pending) }
        return checkNotNull(
            context.contentResolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                arrayOf(MediaStore.MediaColumns._ID),
                query,
                null,
            ),
        ).use { it.count }
    }

    @Test
    fun importViewAndPlayLeaveNoPlaintextAndNoStrayFile() {
        compose.waitForTag(StatusStateTags.EMPTY)
        val directory = File(context.noBackupFilesDir, "test-scan-${UUID.randomUUID()}").apply { mkdirs() }
        sources = directory
        val photo = File(directory, "photo").apply { MediaFixtures.writeJpeg(this, 1600, 1200, seed = 41) }
        val video = VideoFixtures.writeNoiseMp4(File(directory, "video"), 640, 360, 6, 4_000_000, seed = 42).file
        val secrets = needles(photo) + needles(video)
        val before = allFiles().filterNot { it.startsWith(directory.canonicalPath) }.toSet()

        import(photo)
        import(video)
        val photoId = idOf(photo)
        val videoId = idOf(video)

        compose.waitForTag(GalleryTags.media(photoId), 20_000)
        compose.onNodeWithTag(GalleryTags.media(photoId)).performClick()
        compose.waitForTag(ViewerTags.IMAGE, 20_000)
        back()
        compose.waitForTag(GalleryTags.media(videoId), 20_000)
        compose.onNodeWithTag(GalleryTags.media(videoId)).performClick()
        compose.waitForTag(PlayerTags.SCREEN, 20_000)
        compose.waitUntil(15_000) { anyViewKeepsScreenOn(compose.activity.window.decorView) }
        runBlocking { delay(2_000) }
        back()
        compose.waitForTag(GalleryTags.media(videoId), 20_000)

        vault.container.vaultAccess.lock()
        runBlocking { delay(500) }
        directory.deleteRecursively()

        val after = allFiles()
        val layout = VaultStorageLayout.default(context)
        val vaultRoot = layout.root.canonicalPath
        val allowedNew =
            listOf(layout.objectsDirectory.canonicalPath + "/", layout.thumbnailsDirectory.canonicalPath + "/")
        val stray =
            (after - before).filterNot { path ->
                allowedNew.any { path.startsWith(it) } || path.startsWith("$vaultRoot/vault.db")
            }
        assertEquals(emptyList<String>(), stray)
        assertEquals(2, layout.objectsDirectory.list()!!.size)
        assertEquals(
            emptyList<String>(),
            layout.temporaryDirectory
                .list()
                .orEmpty()
                .toList(),
        )

        val holding = after.filter { path -> File(path).let { it.canRead() && it.containsAny(secrets) } }
        assertEquals(emptyList<String>(), holding)

        assertEquals(0, contributed(MediaStore.MATCH_INCLUDE))
        assertEquals(0, contributed(MediaStore.MATCH_ONLY))
        assertTrue(context.cacheDir.walkTopDown().none { it.isFile && it.canonicalPath !in before })
    }
}
