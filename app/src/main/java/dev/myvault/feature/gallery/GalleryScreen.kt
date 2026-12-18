package dev.myvault.feature.gallery

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.IntentSender
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.ImageLoader
import dev.myvault.R
import dev.myvault.core.designsystem.component.EmptyState
import dev.myvault.core.designsystem.component.ErrorState
import dev.myvault.core.designsystem.component.LoadingState
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.component.VaultTopBar
import dev.myvault.core.designsystem.component.VaultTopBarAction
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.feature.mediaimport.ImportDialogs
import dev.myvault.feature.mediaimport.ImportViewModel

object GalleryTags {
    const val IMPORT = "gallery_import"
}

@Composable
fun GalleryRoute(
    onLock: () -> Unit,
    imageLoader: ImageLoader,
    viewModel: GalleryViewModel = viewModel(),
    importViewModel: ImportViewModel<IntentSender> = viewModel(factory = ImportViewModel.Factory),
) {
    val uiState by viewModel.uiState.collectAsState()
    val importState by importViewModel.uiState.collectAsState()
    val deleteRequest by importViewModel.deleteRequest.collectAsState()
    // Photo Picker, one item (ADR 0011): no storage permission; the result is a URI with a temporary grant.
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            importViewModel.onPicked(uri?.toString())
        }
    // System delete dialog (ADR 0012, D2/D3). It is translucent: the activity only pauses, so the vault
    // stays unlocked while it is shown. A failed launch comes back as RESULT_CANCELED with an extra.
    val deleteDialog =
        rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val notShown =
                result.data?.hasExtra(ActivityResultContracts.StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION) ==
                    true
            importViewModel.onDeleteAnswer(if (notShown) null else result.resultCode == Activity.RESULT_OK)
        }
    LaunchedEffect(deleteRequest) {
        val sender = deleteRequest ?: return@LaunchedEffect
        importViewModel.onDeleteRequestLaunched()
        try {
            deleteDialog.launch(IntentSenderRequest.Builder(sender).build())
        } catch (_: ActivityNotFoundException) {
            importViewModel.onDeleteAnswer(null)
        }
    }
    GalleryScreen(
        uiState = uiState,
        onLock = onLock,
        onRetry = viewModel::retry,
        onImport = {
            if (importViewModel.onPickRequested()) {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
        },
        importEnabled = !importState.isRunning,
    )
    ImportDialogs(
        state = importState,
        imageLoader = imageLoader,
        onCancel = importViewModel::cancel,
        onDismissResult = importViewModel::dismissResult,
        onDeleteOriginal = importViewModel::deleteOriginal,
        onKeepOriginal = importViewModel::keepOriginal,
    )
}

/** "Todas as mídias" (spec 9.2). The grid arrives in M9; until then the library looks empty after an import. */
@Composable
fun GalleryScreen(
    uiState: GalleryUiState,
    onLock: () -> Unit,
    onRetry: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
    importEnabled: Boolean = true,
) {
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
            if (importEnabled) {
                ExtendedFloatingActionButton(
                    onClick = onImport,
                    icon = { Icon(painter = painterResource(VaultIcons.Add), contentDescription = null) },
                    text = { Text(text = stringResource(R.string.gallery_import)) },
                    modifier = Modifier.testTag(GalleryTags.IMPORT),
                )
            }
        },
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
    VaultTheme { GalleryScreen(uiState = GalleryUiState.Empty, onLock = {}, onRetry = {}, onImport = {}) }
}

@Preview
@Composable
private fun GalleryErrorPreview() {
    VaultTheme { GalleryScreen(uiState = GalleryUiState.Error, onLock = {}, onRetry = {}, onImport = {}) }
}
