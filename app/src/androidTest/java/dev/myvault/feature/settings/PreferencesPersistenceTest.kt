package dev.myvault.feature.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.database.queryLong
import dev.myvault.core.security.Pin
import dev.myvault.core.session.PinUnlockResult
import dev.myvault.domain.model.AutoLockTimeout
import dev.myvault.domain.model.SortOrder
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Preferences survive a lock and the loss of the process memory (ADR 0019,
 * D2). The new process is simulated with a new [dev.myvault.app.AppContainer]
 * over the same files and Keystore keys: the instrumentation runs in the
 * app process, which cannot be killed from inside the test.
 */
@RunWith(AndroidJUnit4::class)
class PreferencesPersistenceTest {
    @get:Rule
    val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)

    private fun unlock(container: dev.myvault.app.AppContainer) {
        val result = runBlocking { container.vaultAccess.unlockWithPin(Pin.of(VaultTestRule.PIN.toCharArray())) }
        assertEquals(PinUnlockResult.Unlocked, result)
    }

    @Test
    fun preferencesSurviveLockAndProcessDeath() {
        val container = vault.container
        assertEquals(AutoLockTimeout.IMMEDIATE, container.preferences.autoLock.value)
        assertEquals(SortOrder.NEWEST_FIRST, container.galleryOrder.order.value)

        assertTrue(runBlocking { container.preferences.setAutoLock(AutoLockTimeout.MINUTE_1) })
        container.galleryOrder.toggle()
        // The order is written in the background; wait for the row.
        runBlocking {
            withTimeout(5_000) {
                while (
                    checkNotNull(container.session.databaseOrNull())
                        .database
                        .queryLong("SELECT COUNT(*) FROM app_settings WHERE `key` = 'gallery_order'") == 0L
                ) {
                    delay(20)
                }
            }
        }

        container.vaultAccess.lock()
        unlock(container)
        assertEquals(AutoLockTimeout.MINUTE_1, container.preferences.autoLock.value)
        assertEquals(SortOrder.OLDEST_FIRST, container.galleryOrder.order.value)

        val restarted = VaultTestRule.restartProcess()
        assertEquals(AutoLockTimeout.IMMEDIATE, restarted.preferences.autoLock.value)
        assertEquals(SortOrder.NEWEST_FIRST, restarted.galleryOrder.order.value)
        unlock(restarted)
        // Loaded while the session opened, before the gate showed the vault.
        assertEquals(AutoLockTimeout.MINUTE_1, restarted.preferences.autoLock.value)
        assertEquals(SortOrder.OLDEST_FIRST, restarted.galleryOrder.order.value)
        restarted.vaultAccess.lock()
    }
}
