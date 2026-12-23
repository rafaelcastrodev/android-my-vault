package dev.myvault.robustness

import androidx.room3.useReaderConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.VaultApplication
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.security.Pin
import dev.myvault.core.session.GateState
import dev.myvault.core.session.PinUnlockResult
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.MediaKind
import dev.myvault.testing.LargeSources
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Properties

/**
 * Upgrade with data from an M13 build (schema v2, versionCode 1) to this
 * build (ADR 0020). Opt-in (`-e vaultUpgrade verify`), after the host has
 * installed the M13 APK, seeded a vault with three photos, one video and a
 * folder (`noBackupFilesDir/test-upgrade/state.properties`), and installed
 * this APK over it with `adb install -r`. The new process unlocks with the
 * same PIN; migration 2→3 runs; every item, the folder and every object are
 * still there and decrypt to the original bytes. Wipes the vault at the end.
 */
@RunWith(AndroidJUnit4::class)
class UpgradeFromM13Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val stateDirectory = File(context.noBackupFilesDir, "test-upgrade")

    @Test
    fun dataFromTheM13BuildSurvivesTheUpgrade() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("vaultUpgrade") == "verify")
        try {
            val state = Properties().apply { File(stateDirectory, "state.properties").inputStream().use { load(it) } }
            val ids = state.getProperty("ids").split(",")
            val shas = state.getProperty("shas").split(",")
            val container = (context.applicationContext as VaultApplication).container
            runBlocking { withTimeout(5_000) { container.vaultAccess.gateState.first { it != GateState.CHECKING } } }
            assertEquals(GateState.LOCKED, container.vaultAccess.gateState.value)
            runBlocking {
                assertEquals(
                    PinUnlockResult.Unlocked,
                    container.vaultAccess.unlockWithPin(Pin.of(VaultTestRule.PIN.toCharArray())),
                )
                withTimeout(30_000) { while (!container.storageMaintenance.isDone) delay(50) }
            }
            val database = checkNotNull(container.session.databaseOrNull()).database
            val (version, settingsTable) =
                runBlocking {
                    database.useReaderConnection { connection ->
                        val version =
                            connection.usePrepared("PRAGMA user_version") {
                                it.step()
                                it.getLong(0)
                            }
                        val table =
                            connection.usePrepared(
                                "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'app_settings'",
                            ) {
                                it.step()
                                it.getLong(0)
                            }
                        version to table
                    }
                }
            assertEquals("schema migrated to v3", 3L, version)
            assertEquals(1L, settingsTable)

            val repository = RoomMediaRepository(database)
            val cipher = checkNotNull(container.session.withKeys { it.objectCipher })
            ids.forEachIndexed { index, id ->
                val item = runBlocking { checkNotNull(repository.get(id)) { "item $index missing" } }
                assertEquals(if (index == 3) MediaKind.VIDEO else MediaKind.IMAGE, item.kind)
                assertNotNull("thumbnail kept", item.thumbnailName)
                val digest = runBlocking { container.objectStore.verify(ObjectKind.CONTENT, item.objectName, cipher) }
                assertEquals("content of item $index", shas[index], LargeSources.hex(digest.sha256))
                assertTrue(
                    File(VaultTestRule.vaultDirectory(), "thumbs/${item.thumbnailName}").exists(),
                )
            }
            val moved = runBlocking { checkNotNull(repository.get(state.getProperty("folderItem"))) }
            assertEquals(state.getProperty("folderId"), moved.folderId)
            val total =
                runBlocking {
                    database.useReaderConnection { connection ->
                        connection.usePrepared("SELECT COUNT(*) FROM media_items") {
                            it.step()
                            it.getLong(0)
                        }
                    }
                }
            assertEquals(ids.size.toLong(), total)
        } finally {
            stateDirectory.deleteRecursively()
            VaultTestRule.reset()
        }
    }
}
