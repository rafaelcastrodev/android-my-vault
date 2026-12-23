package dev.myvault.feature.export

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.myvault.R
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.data.media.ExportFailure
import dev.myvault.data.media.ExportPhase
import dev.myvault.data.media.ExportRemoval
import dev.myvault.data.media.ExportReport
import dev.myvault.data.media.ExportState
import dev.myvault.data.media.ExportStop
import dev.myvault.data.media.MediaExportGateway
import kotlin.math.roundToInt

object ExportTags {
    const val CONFIRM_DIALOG = "export_confirm_dialog"
    const val KEEP = "export_keep"
    const val REMOVE = "export_remove"
    const val CONFIRM = "export_confirm"
    const val DISMISS = "export_dismiss"
    const val PROGRESS = "export_progress"
    const val CANCEL = "export_cancel"
    const val RESULT = "export_result"
    const val RESULT_OK = "export_result_ok"
}

/** Dialogs are separate windows: FLAG_SECURE is set on them explicitly (ADR 0009, D1). */
private val secureDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

private val secureModal =
    DialogProperties(
        dismissOnBackPress = false,
        dismissOnClickOutside = false,
        securePolicy = SecureFlagPolicy.SecureOn,
    )

private val OPTION_MIN_HEIGHT = 48.dp

/** The confirmation of [export], when open. */
@Composable
fun ExportConfirmationHost(export: MediaExport) {
    val pending by export.pending.collectAsState()
    pending?.let {
        ExportConfirmationDialog(
            count = it.ids.size,
            removeAfter = it.removeAfter,
            onRemoveAfterChange = export::setRemoveAfter,
            onConfirm = export::confirm,
            onDismiss = export::dismiss,
        )
    }
}

/**
 * Progress and result of the running or last export, shown once above every
 * unlocked screen: the viewer or player that started it may close, and a
 * batch stopped by a lock reports after the next unlock.
 */
@Composable
fun ExportStatusHost(exporter: MediaExportGateway) {
    val state by exporter.state.collectAsState()
    when (val current = state) {
        ExportState.Idle -> {}

        is ExportState.Running -> {
            ExportProgressDialog(current, exporter::cancel)
        }

        is ExportState.Finished -> {
            ExportResultDialog(current.report, exporter::dismissResult)
        }
    }
}

/**
 * Asks before decrypted copies leave the vault (ADR 0021): how many, whether
 * they stay in the vault (E3), who will see them and which date they may
 * get (E7).
 */
@Composable
fun ExportConfirmationDialog(
    count: Int,
    removeAfter: Boolean,
    onRemoveAfterChange: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = secureDialog,
        modifier = Modifier.testTag(ExportTags.CONFIRM_DIALOG),
        title = { Text(pluralStringResource(R.plurals.export_title, count, count)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(VaultTheme.spacing.small),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Text(pluralStringResource(R.plurals.export_message, count))
                Text(stringResource(R.string.export_date_note))
                Column(Modifier.selectableGroup()) {
                    Option(
                        text = stringResource(R.string.export_keep),
                        selected = !removeAfter,
                        onSelect = { onRemoveAfterChange(false) },
                        modifier = Modifier.testTag(ExportTags.KEEP),
                    )
                    Option(
                        text = stringResource(R.string.export_remove),
                        selected = removeAfter,
                        onSelect = { onRemoveAfterChange(true) },
                        modifier = Modifier.testTag(ExportTags.REMOVE),
                    )
                }
                if (removeAfter) Text(stringResource(R.string.export_remove_note))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag(ExportTags.CONFIRM)) {
                Text(stringResource(R.string.export_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag(ExportTags.DISMISS)) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun Option(
    text: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VaultTheme.spacing.small),
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = OPTION_MIN_HEIGHT)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(text)
    }
}

@Composable
fun ExportProgressDialog(
    progress: ExportState.Running,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = {},
        properties = secureModal,
        modifier = Modifier.testTag(ExportTags.PROGRESS),
        title = { Text(stringResource(R.string.export_progress_title)) },
        text = {
            KeepDialogScreenOn()
            Column(
                verticalArrangement = Arrangement.spacedBy(VaultTheme.spacing.small),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                if (progress.itemCount > 1) {
                    Text(
                        text =
                            stringResource(
                                R.string.export_item_progress,
                                progress.itemIndex + 1,
                                progress.itemCount,
                            ),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                Text(
                    stringResource(
                        when (progress.phase) {
                            ExportPhase.COPYING -> R.string.export_phase_copying
                            ExportPhase.VERIFYING -> R.string.export_phase_verifying
                            ExportPhase.REMOVING -> R.string.export_phase_removing
                        },
                    ),
                )
                val fraction = progress.fraction
                if (fraction == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    Text(
                        text = stringResource(R.string.export_progress_percent, (fraction * 100).roundToInt()),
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
                modifier = Modifier.testTag(ExportTags.CANCEL),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/** Share of the current step that is done; `null` when its size is unknown. */
internal val ExportState.Running.fraction: Float?
    get() {
        val total = totalBytes ?: return null
        if (total <= 0 || phase == ExportPhase.REMOVING) return null
        return (processedBytes.toDouble() / total).toFloat().coerceIn(0f, 1f)
    }

/**
 * `keepScreenOn` on the dialog's own view (ADR 0021, E5): turning the screen
 * off locks the vault and cancels the export. The import and the player use
 * the activity's view, so neither clears the other's flag.
 */
@Composable
private fun KeepDialogScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/** Counts only: how many were exported, why others were not, and what happened in the vault (E4). */
@Composable
fun ExportResultDialog(
    report: ExportReport,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = secureModal,
        modifier = Modifier.testTag(ExportTags.RESULT),
        title = { Text(stringResource(report.title())) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(VaultTheme.spacing.small),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                if (report.exported > 0) {
                    Text(pluralStringResource(R.plurals.export_done, report.exported, report.exported))
                }
                report.failures.forEach { (reason, count) ->
                    val label = pluralStringResource(R.plurals.export_not_exported, count, count)
                    Text(stringResource(R.string.export_failure_line, label, stringResource(reason.text())))
                }
                if (report.notReached > 0) {
                    val label =
                        pluralStringResource(R.plurals.export_not_exported, report.notReached, report.notReached)
                    val reason =
                        if (report.stop ==
                            ExportStop.LOCKED
                        ) {
                            R.string.export_stop_locked
                        } else {
                            R.string.export_stop_cancelled
                        }
                    Text(stringResource(R.string.export_failure_line, label, stringResource(reason)))
                }
                RemovalText(report)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag(ExportTags.RESULT_OK)) {
                Text(stringResource(R.string.action_ok))
            }
        },
    )
}

private fun ExportReport.title(): Int =
    when {
        stop == ExportStop.LOCKED -> R.string.export_result_locked
        stop == ExportStop.CANCELLED -> R.string.export_result_cancelled
        exported == 0 -> R.string.export_result_none
        failures.isNotEmpty() -> R.string.export_result_partial
        else -> R.string.export_result_done
    }

private fun ExportFailure.text(): Int =
    when (this) {
        ExportFailure.UNREADABLE -> R.string.export_failed_unreadable
        ExportFailure.UNSUPPORTED_TYPE -> R.string.export_failed_type
        ExportFailure.STORAGE_FULL -> R.string.export_failed_space
        ExportFailure.VALIDATION_FAILED -> R.string.export_failed_validation
        ExportFailure.GALLERY_ERROR -> R.string.export_failed_gallery
        ExportFailure.INTERNAL_ERROR -> R.string.export_failed_generic
    }

@Composable
private fun RemovalText(report: ExportReport) {
    when (val removal = report.removal) {
        ExportRemoval.NotRequested, ExportRemoval.Interrupted -> {
            Text(stringResource(R.string.export_vault_unchanged))
        }

        ExportRemoval.ImportBusy -> {
            Text(stringResource(R.string.export_vault_import_busy))
        }

        ExportRemoval.Failed -> {
            Text(stringResource(R.string.export_vault_failed))
        }

        is ExportRemoval.Done -> {
            if (removal.count == 0) {
                Text(stringResource(R.string.export_vault_unchanged))
            } else {
                Text(pluralStringResource(R.plurals.export_vault_removed, removal.count, removal.count))
            }
            if (removal.unconfirmed > 0) {
                Text(pluralStringResource(R.plurals.export_vault_unconfirmed, removal.unconfirmed, removal.unconfirmed))
            }
            if (removal.filesPending) Text(stringResource(R.string.export_vault_files_pending))
        }
    }
}
