package dev.myvault

import android.app.Application
import androidx.annotation.VisibleForTesting
import dev.myvault.app.AppContainer
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Holds the application-scoped [AppContainer] (manual dependency injection, ADR 0009 D3). */
class VaultApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.vaultAccess.refresh()
    }

    /** Decoded thumbnails are dropped on any trim signal (ADR 0013, D3). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        container.images.onTrimMemory()
    }

    /**
     * Instrumented tests start each case from a fresh container after resetting
     * the vault files. The old container is retired as a process death would:
     * its database handle is closed and its background work finished before the
     * replacement can open the same file (a second connection otherwise meets
     * `SQLITE_BUSY` from the old one).
     */
    @VisibleForTesting
    fun replaceContainer(replacement: AppContainer) {
        val retired = container
        retired.vaultAccess.lock()
        runBlocking {
            withTimeout(RETIRE_TIMEOUT_MS) {
                retired.session.awaitPendingClose()
                retired.applicationScope.coroutineContext.job
                    .cancelAndJoin()
            }
        }
        container = replacement
        replacement.vaultAccess.refresh()
    }

    private companion object {
        const val RETIRE_TIMEOUT_MS = 10_000L
    }
}
