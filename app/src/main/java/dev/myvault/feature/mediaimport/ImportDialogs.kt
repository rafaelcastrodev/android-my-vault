package dev.myvault.feature.mediaimport

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.myvault.R
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.data.media.ImportFailure
import dev.myvault.data.media.ImportPhase
import dev.myvault.data.media.ImportResult
import dev.myvault.domain.model.MediaKind
import kotlin.math.roundToInt

object ImportDialogTags {
    const val PROGRESS = "import_progress"
    const val CANCEL = "import_cancel"
    const val RESULT = "import_result"
    const val PREVIEW = "import_preview"
    const val DISMISS = "import_dismiss"
}

/** Dialogs are separate windows: FLAG_SECURE is set on them explicitly (ADR 0009, D1). */
private val secureModal =
    DialogProperties(
        dismissOnBackPress = false,
        dismissOnClickOutside = false,
        securePolicy = SecureFlagPolicy.SecureOn,
    )

/** Progress or result of the import, whichever applies. */
@Composable
fun ImportDialogs(
    state: ImportUiState,
    onCancel: () -> Unit,
    onDismissResult: () -> Unit,
) {
    val progress = state.progress
    val result = state.result
    when {
        progress != null -> ImportProgressDialog(progress, onCancel)
        result != null -> ImportResultDialog(result, state.preview, onDismissResult)
    }
}

@Composable
fun ImportProgressDialog(
    progress: ImportProgressUi,
    onCancel: () -> Unit,
) {
    val phase =
        stringResource(
            when (progress.phase) {
                ImportPhase.COPYING -> R.string.import_phase_copying
                ImportPhase.ENCRYPTING -> R.string.import_phase_encrypting
                ImportPhase.VERIFYING -> R.string.import_phase_verifying
            },
        )
    AlertDialog(
        onDismissRequest = {},
        properties = secureModal,
        modifier = Modifier.testTag(ImportDialogTags.PROGRESS),
        title = { Text(text = stringResource(R.string.import_progress_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(VaultTheme.spacing.small),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Text(text = phase)
                val fraction = progress.fraction
                if (fraction == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    Text(
                        text = stringResource(R.string.import_progress_percent, (fraction * 100).roundToInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onCancel,
                enabled = progress.cancellable,
                modifier = Modifier.testTag(ImportDialogTags.CANCEL),
            ) {
                Text(text = stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
fun ImportResultDialog(
    result: ImportResult,
    preview: ImageBitmap?,
    onDismiss: () -> Unit,
) {
    val (title, message) = resultTexts(result)
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = secureModal,
        modifier = Modifier.testTag(ImportDialogTags.RESULT),
        title = { Text(text = title) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(VaultTheme.spacing.medium),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (preview != null) {
                    Image(
                        bitmap = preview,
                        contentDescription = stringResource(R.string.import_preview_description),
                        contentScale = ContentScale.Fit,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .testTag(ImportDialogTags.PREVIEW),
                    )
                }
                Text(text = message)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag(ImportDialogTags.DISMISS)) {
                Text(text = stringResource(R.string.action_ok))
            }
        },
    )
}

@Composable
private fun resultTexts(result: ImportResult): Pair<String, String> =
    when (result) {
        is ImportResult.Imported -> {
            stringResource(
                if (result.kind ==
                    MediaKind.VIDEO
                ) {
                    R.string.import_done_video_title
                } else {
                    R.string.import_done_photo_title
                },
            ) to stringResource(R.string.import_done_message)
        }

        is ImportResult.AlreadyInVault -> {
            stringResource(R.string.import_duplicate_title) to stringResource(R.string.import_duplicate_message)
        }

        ImportResult.Cancelled -> {
            stringResource(R.string.import_cancelled_title) to stringResource(R.string.import_cancelled_message)
        }

        ImportResult.Interrupted -> {
            stringResource(R.string.import_interrupted_title) to stringResource(R.string.import_interrupted_message)
        }

        is ImportResult.Failed -> {
            stringResource(R.string.import_failed_title) to
                stringResource(
                    when (result.reason) {
                        ImportFailure.SOURCE_UNREADABLE -> R.string.import_failed_source

                        ImportFailure.UNSUPPORTED_TYPE -> R.string.import_failed_type

                        ImportFailure.STORAGE_FULL -> R.string.import_failed_space

                        ImportFailure.VALIDATION_FAILED -> R.string.import_failed_validation

                        ImportFailure.STORAGE_ERROR,
                        ImportFailure.INTERNAL_ERROR,
                        -> R.string.import_failed_generic
                    },
                )
        }
    }

@Preview
@Composable
private fun ImportProgressPreview() {
    VaultTheme {
        ImportProgressDialog(ImportProgressUi(ImportPhase.ENCRYPTING, 0.42f, cancellable = true), onCancel = {})
    }
}

@Preview
@Composable
private fun ImportResultPreview() {
    VaultTheme {
        ImportResultDialog(ImportResult.Failed(ImportFailure.STORAGE_FULL), preview = null, onDismiss = {})
    }
}
