package dev.myvault.feature.folders

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import dev.myvault.R
import dev.myvault.core.designsystem.component.EmptyState
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.component.VaultTopBar
import dev.myvault.core.designsystem.theme.VaultTheme
import kotlinx.coroutines.launch

@Composable
fun FoldersRoute() {
    FoldersScreen()
}

/** Virtual folders (spec 9.3). Placeholder until folders are persisted (M2) and managed (M12). */
@Composable
fun FoldersScreen(modifier: Modifier = Modifier) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val notAvailable = stringResource(R.string.feature_not_available)
    Scaffold(
        modifier = modifier,
        topBar = { VaultTopBar(title = stringResource(R.string.folders_title)) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { scope.launch { snackbarHostState.showSnackbar(notAvailable) } },
                icon = { Icon(painter = painterResource(VaultIcons.Add), contentDescription = null) },
                text = { Text(text = stringResource(R.string.folders_create)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        EmptyState(
            icon = VaultIcons.Folder,
            title = stringResource(R.string.folders_empty_title),
            message = stringResource(R.string.folders_empty_message),
            modifier = Modifier.padding(padding),
        )
    }
}

@Preview
@Composable
private fun FoldersScreenPreview() {
    VaultTheme { FoldersScreen() }
}
