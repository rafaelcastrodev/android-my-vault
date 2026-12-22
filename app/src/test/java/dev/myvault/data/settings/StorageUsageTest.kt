package dev.myvault.data.settings

import dev.myvault.domain.model.MediaKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class StorageUsageTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun write(
        path: String,
        size: Int,
    ) = File(folder.root, path).apply {
        parentFile!!.mkdirs()
        writeBytes(ByteArray(size))
    }

    @Test
    fun sumsEveryFileUnderTheVaultAndCountsByKind() =
        runTest {
            write("objects/a", 1000)
            write("thumbs/b", 200)
            write("keys/pin.slot", 30)
            write("vault.db", 4096)
            File(folder.root, "tmp").mkdirs()
            val usage =
                VaultStorageUsage(
                    counts = { mapOf(MediaKind.IMAGE to 3, MediaKind.VIDEO to 2) },
                    root = folder.root,
                    freeSpace = { 123_456L },
                    dispatcher = UnconfinedTestDispatcher(testScheduler),
                )
            assertEquals(
                StorageSummary(photos = 3, videos = 2, vaultBytes = 5326, freeBytes = 123_456),
                usage.summary(),
            )
        }

    @Test
    fun missingKindsCountAsZero() =
        runTest {
            val usage =
                VaultStorageUsage(
                    counts = { mapOf(MediaKind.VIDEO to 1) },
                    root = folder.root,
                    freeSpace = { -1L },
                    dispatcher = UnconfinedTestDispatcher(testScheduler),
                )
            assertEquals(StorageSummary(0, 1, 0, 0), usage.summary())
        }

    @Test
    fun lockedOrFailingGivesNoSummary() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            assertNull(VaultStorageUsage({ null }, folder.root, dispatcher = dispatcher).summary())
            assertNull(VaultStorageUsage({ error("database closed") }, folder.root, dispatcher = dispatcher).summary())
        }
}
