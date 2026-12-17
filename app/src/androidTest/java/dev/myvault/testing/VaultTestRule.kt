package dev.myvault.testing

import androidx.test.platform.app.InstrumentationRegistry
import dev.myvault.VaultApplication
import dev.myvault.app.AppContainer
import dev.myvault.core.security.KeystoreBiometricKeyStore
import dev.myvault.core.security.KeystoreSlotKeyStore
import dev.myvault.core.security.Pin
import dev.myvault.core.session.CreateResult
import dev.myvault.core.session.GateState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.rules.ExternalResource
import java.io.File

/**
 * Puts the app's real vault (files under `noBackupFilesDir/vault` and the
 * production Keystore aliases) in a known state before the activity starts,
 * with a fresh [AppContainer], and wipes it afterwards. Use as the outer rule
 * around the Compose rule.
 */
class VaultTestRule(
    private val initial: Initial,
) : ExternalResource() {
    enum class Initial { EMPTY, LOCKED, UNLOCKED }

    lateinit var container: AppContainer
        private set

    override fun before() {
        container = reset()
        if (initial == Initial.EMPTY) return
        runBlocking {
            check(container.vaultAccess.createVault(Pin.of(PIN.toCharArray())) == CreateResult.Created)
            container.vaultAccess.finishSetup()
        }
        if (initial == Initial.LOCKED) container.vaultAccess.lock()
    }

    override fun after() {
        reset()
    }

    companion object {
        const val PIN = "802613"
        const val WRONG_PIN = "802614"
        const val UNLOCK_TIMEOUT_MS = 20_000L

        private val application: VaultApplication
            get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as VaultApplication

        fun vaultDirectory(): File = File(application.noBackupFilesDir, "vault")

        /** Locks, deletes vault files and keys, installs a fresh container and waits for its first gate. */
        fun reset(): AppContainer {
            val app = application
            app.container.vaultAccess.lock()
            vaultDirectory().deleteRecursively()
            KeystoreSlotKeyStore().delete()
            KeystoreBiometricKeyStore().delete()
            val container = AppContainer(app)
            app.replaceContainer(container)
            runBlocking { withTimeout(5_000) { container.vaultAccess.gateState.first { it != GateState.CHECKING } } }
            return container
        }
    }
}
