package dev.myvault.feature.gallery

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.myvault.R
import dev.myvault.core.designsystem.component.EmptyState
import dev.myvault.core.designsystem.component.ErrorState
import dev.myvault.core.designsystem.component.LoadingState
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.component.VaultTopBar
import dev.myvault.core.designsystem.component.VaultTopBarAction
import dev.myvault.core.designsystem.theme.VaultTheme
import kotlinx.coroutines.launch

@Composable
fun GalleryRoute(
    onLock: () -> Unit,
    viewModel: GalleryViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    GalleryScreen(uiState = uiState, onLock = onLock, onRetry = viewModel::retry)
}

/** "Todas as mídias" (spec 9.2). Import is a placeholder until M6. */
@Composable
fun GalleryScreen(
    uiState: GalleryUiState,
    onLock: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val notAvailable = stringResource(R.string.feature_not_available)
    Scaffold(
        modifier = modifier,
        topBar = {
            VaultTopBar(
                title = stringResource(R.string.gallery_title),
                actions = {
                    VaultTopBarAction(
                        icon = VaultIcons.Lock,
                        contentDescription = stringResource(R.string.action_lock),
                        onClick = onLock,
                    )
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { scope.launch { snackbarHostState.showSnackbar(notAvailable) } },
                icon = { Icon(painter = painterResource(VaultIcons.Add), contentDescription = null) },
                text = { Text(text = stringResource(R.string.gallery_import)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val contentModifier = Modifier.padding(padding)
        when (uiState) {
            GalleryUiState.Loading -> {
                LoadingState(modifier = contentModifier)
            }

            GalleryUiState.Empty -> {
                EmptyState(
                    icon = VaultIcons.Gallery,
                    title = stringResource(R.string.gallery_empty_title),
                    message = stringResource(R.string.gallery_empty_message),
                    modifier = contentModifier,
                )
            }

            GalleryUiState.Error -> {
                ErrorState(
                    message = stringResource(R.string.status_error_message),
                    onRetry = onRetry,
                    modifier = contentModifier,
                )
            }
        }
    }
}

@Preview
@Composable
private fun GalleryEmptyPreview() {
    VaultTheme { GalleryScreen(uiState = GalleryUiState.Empty, onLock = {}, onRetry = {}) }
}

@Preview
@Composable
private fun GalleryErrorPreview() {
    VaultTheme { GalleryScreen(uiState = GalleryUiState.Error, onLock = {}, onRetry = {}) }
}
