package dev.myvault.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.ImageLoader
import dev.myvault.app.navigation.VaultNavHost
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.core.session.GateState
import dev.myvault.data.media.MediaExportGateway
import dev.myvault.feature.lock.LockRoute
import dev.myvault.feature.lock.UnrecoverableReason
import dev.myvault.feature.lock.UnrecoverableScreen
import dev.myvault.feature.setup.SetupRoute

object VaultAppTags {
    const val CHECKING = "gate_checking"
}

/**
 * Root composable and lock gate (ADR 0006, ADR 0009). Exactly one branch is
 * composed: while not unlocked, the navigation tree, its saved UI state and
 * its entry-scoped ViewModels are disposed, so system back cannot reach
 * vault content.
 */
@Composable
fun VaultApp(
    imageLoader: ImageLoader,
    exporter: MediaExportGateway,
    sessionViewModel: VaultSessionViewModel = viewModel(factory = VaultSessionViewModel.Factory),
) {
    // collectAsState (not the lifecycle-aware variant): the gate must reflect a lock that
    // happens while the activity is stopped before the first frame after it restarts.
    val gate by sessionViewModel.gateState.collectAsState()
    VaultTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            when (gate) {
                GateState.CHECKING -> {
                    Box(modifier = Modifier.fillMaxSize().testTag(VaultAppTags.CHECKING))
                }

                GateState.FIRST_ACCESS -> {
                    SetupRoute()
                }

                GateState.LOCKED -> {
                    LockRoute()
                }

                GateState.UNLOCKED -> {
                    VaultNavHost(
                        navigator = sessionViewModel.navigator,
                        onLock = sessionViewModel::lock,
                        imageLoader = imageLoader,
                        exporter = exporter,
                    )
                }

                GateState.UNRECOVERABLE -> {
                    UnrecoverableScreen()
                }

                GateState.DATABASE_UNREADABLE -> {
                    UnrecoverableScreen(reason = UnrecoverableReason.DATABASE_UNREADABLE)
                }
            }
        }
    }
}
