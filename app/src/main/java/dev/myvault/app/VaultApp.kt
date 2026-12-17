package dev.myvault.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.myvault.app.navigation.VaultNavHost
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.feature.lock.LockRoute

/**
 * Root composable and lock gate. While locked only the lock screen is composed: the
 * navigation tree, its saved UI state and its entry-scoped ViewModels are disposed, so system
 * back cannot reach vault content.
 */
@Composable
fun VaultApp(sessionViewModel: VaultSessionViewModel = viewModel()) {
    // collectAsState (not the lifecycle-aware variant): the gate must reflect a lock that
    // happens while the activity is stopped before the first frame after it restarts.
    val lockState by sessionViewModel.lockState.collectAsState()
    VaultTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            when (lockState) {
                LockState.LOCKED -> {
                    LockRoute(onUnlocked = sessionViewModel::unlock)
                }

                LockState.UNLOCKED -> {
                    VaultNavHost(
                        navigator = sessionViewModel.navigator,
                        onLock = sessionViewModel::lock,
                    )
                }
            }
        }
    }
}
