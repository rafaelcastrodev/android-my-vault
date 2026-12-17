package dev.myvault

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.app.AppContainer
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.security.Pin
import dev.myvault.core.session.GateState
import dev.myvault.core.session.PinUnlockResult
import dev.myvault.core.storage.ObjectNameGenerator
import dev.myvault.core.storage.VaultStorageLayout
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.MediaItem
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.NewMediaItem
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The app's container runs orphan maintenance after a real PIN unlock of the
 * real vault (ADR 0010, D3), once per process, and not while locked; with an
 * empty `media_items` it keeps the objects (D4).
 */
@RunWith(AndroidJUnit4::class)
class StorageMaintenanceTest {
    @get:Rule
    val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)

    private val application =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as VaultApplication
    private val layout = VaultStorageLayout.default(application)
    private val names = ObjectNameGenerator()

    /** Registers one item in the unlocked vault of the rule and stores a file under its object name. */
    private fun addStoredItem(): MediaItem {
        val database = checkNotNull(vault.container.session.databaseOrNull()).database
        val item =
            runBlocking {
                RoomMediaRepository(database).add(
                    NewMediaItem(
                        folderId = null,
                        mimeType = "image/jpeg",
                        kind = MediaKind.IMAGE,
                        fileSize = 1,
                        originalDate = null,
                        durationMs = null,
                        width = null,
                        height = null,
                        encryptionVersion = 1,
                        objectName = ObjectNameGenerator().next(),
                        thumbnailName = null,
                        contentSha256 = null,
                    ),
                )
            }
        layout.ensureDirectories()
        layout.objectFile(ObjectKind.CONTENT, item.objectName).writeBytes(byteArrayOf(9))
        return item
    }

    /** Locks the rule's container and installs a fresh one, whose maintenance has not run yet. */
    private fun freshLockedContainer(): AppContainer {
        vault.container.vaultAccess.lock()
        val container = AppContainer(application)
        application.replaceContainer(container)
        runBlocking { withTimeout(5_000) { container.vaultAccess.gateState.first { it != GateState.CHECKING } } }
        return container
    }

    private fun unlock(container: AppContainer) =
        runBlocking {
            assertEquals(
                PinUnlockResult.Unlocked,
                container.vaultAccess.unlockWithPin(Pin.of(VaultTestRule.PIN.toCharArray())),
            )
        }

    private fun awaitMaintenance(container: AppContainer) =
        runBlocking { withTimeout(10_000) { while (!container.storageMaintenance.isDone) delay(50) } }

    @Test
    fun maintenanceRunsAfterUnlockOnly() {
        val item = addStoredItem()
        val container = freshLockedContainer()
        val leftover = File(layout.temporaryDirectory, names.next()).apply { writeBytes(byteArrayOf(1)) }
        val orphan = layout.objectFile(ObjectKind.CONTENT, names.next()).apply { writeBytes(byteArrayOf(2)) }

        runBlocking { delay(500) }
        assertFalse(container.storageMaintenance.isDone)
        assertTrue(leftover.exists() && orphan.exists())

        unlock(container)
        awaitMaintenance(container)
        assertFalse(leftover.exists())
        assertFalse(orphan.exists())
        assertTrue(layout.objectFile(ObjectKind.CONTENT, item.objectName).exists())

        // Once per process: a later leftover waits for the next process.
        val later = File(layout.temporaryDirectory, names.next()).apply { writeBytes(byteArrayOf(3)) }
        container.vaultAccess.lock()
        unlock(container)
        runBlocking { delay(500) }
        assertTrue(later.exists())
    }

    @Test
    fun emptyDatabaseKeepsObjects() {
        val container = freshLockedContainer()
        layout.ensureDirectories()
        val leftover = File(layout.temporaryDirectory, names.next()).apply { writeBytes(byteArrayOf(1)) }
        val unreferenced = layout.objectFile(ObjectKind.CONTENT, names.next()).apply { writeBytes(byteArrayOf(2)) }

        unlock(container)
        awaitMaintenance(container)
        assertFalse(leftover.exists())
        assertTrue(unreferenced.exists())
    }
}
