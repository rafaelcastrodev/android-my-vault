package dev.myvault

import android.app.Application
import androidx.annotation.VisibleForTesting
import dev.myvault.app.AppContainer

/** Holds the application-scoped [AppContainer] (manual dependency injection, ADR 0009 D3). */
class VaultApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.vaultAccess.refresh()
    }

    /** Instrumented tests start each case from a fresh container after resetting the vault files. */
    @VisibleForTesting
    fun replaceContainer(replacement: AppContainer) {
        container.vaultAccess.lock()
        container = replacement
        replacement.vaultAccess.refresh()
    }
}
