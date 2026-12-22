package dev.myvault.feature.settings

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.myvault.R
import dev.myvault.core.designsystem.component.PinEntryLayout
import dev.myvault.core.designsystem.component.PinEntryStatusText
import dev.myvault.core.designsystem.component.PinEntryTags
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.component.VaultTopBar
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.data.settings.StorageSummary
import dev.myvault.domain.model.AutoLockTimeout
import dev.myvault.feature.lock.BiometricPromptEffect
import dev.myvault.feature.lock.formatLockout
import kotlinx.coroutines.launch

object SettingsTags {
    const val LIST = "settings_list"
    const val LOCK_NOW = "settings_lock_now"
    const val BIOMETRICS = "settings_biometrics"
    const val BIOMETRIC_PIN = "settings_biometric_pin"
    const val CHANGE_PIN = "settings_change_pin"
    const val PIN_CHANGE = "settings_pin_change"
    const val PIN_CHANGE_PROGRESS = "settings_pin_change_progress"
    const val AUTO_LOCK = "settings_auto_lock"
    const val AUTO_LOCK_DIALOG = "settings_auto_lock_dialog"
    const val STORAGE = "settings_storage"
    const val STORAGE_LOADING = "settings_storage_loading"
    const val VERSION = "settings_version"
    const val LICENSES = "settings_licenses"

    fun autoLockOption(timeout: AutoLockTimeout) = "settings_auto_lock_${timeout.name.lowercase()}"
}

@Composable
fun SettingsRoute(
    onLock: () -> Unit,
    onOpenLicenses: () -> Unit,
    viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.Factory),
) {
    val uiState by viewModel.uiState.collectAsState()
    val pinChange by viewModel.pinChange.state.collectAsState()
    val promptCipher by viewModel.biometricPrompt.collectAsState()
    BiometricPromptEffect(
        cipher = promptCipher,
        title = stringResource(R.string.biometric_prompt_enroll_title),
        negativeText = stringResource(R.string.biometric_prompt_cancel),
        onShown = viewModel::onBiometricPromptShown,
        onSucceeded = viewModel::onBiometricSucceeded,
        onDismissed = viewModel::onBiometricDismissed,
    )
    BackHandler(enabled = uiState.pinEntry != null) { viewModel.onPinEntryCancelled() }
    // While the slot is being re-sealed, back is consumed and ignored (the change cannot be abandoned).
    BackHandler(enabled = pinChange != null) { viewModel.pinChange.onBack() }
    val change = pinChange
    if (change != null) {
        PinChangeScreen(
            state = change,
            onDigit = viewModel.pinChange::onDigit,
            onBackspace = viewModel.pinChange::onBackspace,
            onCancel = viewModel.pinChange::cancel,
        )
        return
    }
    SettingsScreen(
        uiState = uiState,
        onLock = onLock,
        onBiometricToggled = viewModel::onBiometricToggled,
        onDigit = viewModel::onDigit,
        onBackspace = viewModel::onBackspace,
        onPinEntryCancelled = viewModel::onPinEntryCancelled,
        onMessageShown = viewModel::onMessageShown,
        onChangePin = viewModel::onChangePinRequested,
        onAutoLockClicked = viewModel::onAutoLockClicked,
        onAutoLockSelected = viewModel::onAutoLockSelected,
        onAutoLockDismissed = viewModel::onAutoLockDismissed,
        onOpenLicenses = onOpenLicenses,
    )
}

/** Settings (spec RF-11): security, storage and about (ADR 0009, ADR 0019). */
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    onLock: () -> Unit,
    onBiometricToggled: (Boolean) -> Unit,
    onDigit: (Int) -> Unit,
    onBackspace: () -> Unit,
    onPinEntryCancelled: () -> Unit,
    onMessageShown: () -> Unit,
    onChangePin: () -> Unit,
    onAutoLockClicked: () -> Unit,
    onAutoLockSelected: (AutoLockTimeout) -> Unit,
    onAutoLockDismissed: () -> Unit,
    onOpenLicenses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val entry = uiState.pinEntry
    if (entry != null) {
        BiometricPinScreen(
            entry = entry,
            onDigit = onDigit,
            onBackspace = onBackspace,
            onCancel = onPinEntryCancelled,
            modifier = modifier,
        )
        return
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current
    // Shown from a scope that outlives the effect: consuming the message changes the effect's
    // key, which would otherwise cancel the snackbar as soon as it appears.
    val snackbarScope = rememberCoroutineScope()
    LaunchedEffect(uiState.message) {
        val message = uiState.message ?: return@LaunchedEffect
        val text =
            when (message) {
                SettingsMessage.BIOMETRIC_ENABLED -> R.string.settings_biometrics_enabled
                SettingsMessage.BIOMETRIC_DISABLED -> R.string.settings_biometrics_disabled
                SettingsMessage.BIOMETRIC_FAILED -> R.string.settings_biometrics_failed
                SettingsMessage.AUTO_LOCK_FAILED -> R.string.settings_auto_lock_failed
                SettingsMessage.PIN_CHANGED -> R.string.settings_pin_changed
                SettingsMessage.PIN_CHANGE_FAILED -> R.string.settings_pin_change_failed
            }
        onMessageShown()
        snackbarScope.launch { snackbarHostState.showSnackbar(resources.getString(text)) }
    }
    if (uiState.choosingAutoLock) {
        AutoLockDialog(selected = uiState.autoLock, onSelected = onAutoLockSelected, onDismiss = onAutoLockDismissed)
    }
    Scaffold(
        modifier = modifier,
        topBar = { VaultTopBar(title = stringResource(R.string.settings_title)) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                modifier = Modifier.widthIn(max = VaultTheme.spacing.contentMaxWidth).testTag(SettingsTags.LIST),
            ) {
                item { SectionHeader(text = stringResource(R.string.settings_section_security)) }
                item {
                    ListItem(
                        onClick = onLock,
                        modifier = Modifier.fillMaxWidth().testTag(SettingsTags.LOCK_NOW),
                        leadingContent = {
                            Icon(painter = painterResource(VaultIcons.Lock), contentDescription = null)
                        },
                        supportingContent = { Text(text = stringResource(R.string.settings_lock_now_summary)) },
                    ) {
                        Text(text = stringResource(R.string.settings_lock_now))
                    }
                }
                item {
                    ListItem(
                        onClick = onAutoLockClicked,
                        modifier = Modifier.fillMaxWidth().testTag(SettingsTags.AUTO_LOCK),
                        supportingContent = { Text(text = stringResource(autoLockLabel(uiState.autoLock))) },
                    ) {
                        Text(text = stringResource(R.string.settings_auto_lock))
                    }
                }
                item {
                    ListItem(
                        onClick = onChangePin,
                        modifier = Modifier.fillMaxWidth().testTag(SettingsTags.CHANGE_PIN),
                        supportingContent = { Text(text = stringResource(R.string.settings_change_pin_summary)) },
                    ) {
                        Text(text = stringResource(R.string.settings_change_pin))
                    }
                }
                if (uiState.showBiometricToggle) {
                    item {
                        ListItem(
                            onClick = { onBiometricToggled(!uiState.biometricEnabled) },
                            modifier = Modifier.fillMaxWidth().testTag(SettingsTags.BIOMETRICS),
                            leadingContent = {
                                Icon(painter = painterResource(VaultIcons.Fingerprint), contentDescription = null)
                            },
                            supportingContent = {
                                Text(
                                    text =
                                        stringResource(
                                            if (uiState.biometricEnabled) {
                                                R.string.settings_biometrics_summary_on
                                            } else {
                                                R.string.settings_biometrics_summary_off
                                            },
                                        ),
                                )
                            },
                            trailingContent = {
                                // The row handles the click; the switch only shows the state.
                                Switch(checked = uiState.biometricEnabled, onCheckedChange = null)
                            },
                        ) {
                            Text(text = stringResource(R.string.settings_biometrics))
                        }
                    }
                }
                item { SectionHeader(text = stringResource(R.string.settings_section_storage)) }
                item { StorageSection(uiState.storage) }
                item { SectionHeader(text = stringResource(R.string.settings_section_about)) }
                item {
                    ListItem(modifier = Modifier.testTag(SettingsTags.VERSION)) {
                        Text(text = stringResource(R.string.settings_version, uiState.version))
                    }
                }
                item { Paragraph(text = stringResource(R.string.settings_about_no_backup)) }
                item { Paragraph(text = stringResource(R.string.settings_about_limits)) }
                item {
                    ListItem(
                        onClick = onOpenLicenses,
                        modifier = Modifier.fillMaxWidth().testTag(SettingsTags.LICENSES),
                        supportingContent = { Text(text = stringResource(R.string.settings_licenses_summary)) },
                    ) {
                        Text(text = stringResource(R.string.settings_licenses))
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageSection(storage: StorageState) {
    Column(modifier = Modifier.fillMaxWidth().testTag(SettingsTags.STORAGE)) {
        when (storage) {
            StorageState.Loading -> {
                Row(
                    modifier = Modifier.padding(VaultTheme.spacing.medium).testTag(SettingsTags.STORAGE_LOADING),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.settings_storage_loading),
                        modifier = Modifier.padding(start = VaultTheme.spacing.small),
                    )
                }
            }

            StorageState.Unavailable -> {
                Paragraph(text = stringResource(R.string.settings_storage_unavailable))
            }

            is StorageState.Ready -> {
                StorageRows(storage.summary)
            }
        }
    }
}

@Composable
private fun StorageRows(summary: StorageSummary) {
    val context = LocalContext.current
    StorageRow(R.string.settings_storage_photos, summary.photos.toString())
    StorageRow(R.string.settings_storage_videos, summary.videos.toString())
    StorageRow(R.string.settings_storage_used, Formatter.formatShortFileSize(context, summary.vaultBytes))
    StorageRow(R.string.settings_storage_free, Formatter.formatShortFileSize(context, summary.freeBytes))
}

@Composable
private fun StorageRow(
    label: Int,
    value: String,
) {
    ListItem(trailingContent = { Text(text = value) }) {
        Text(text = stringResource(label))
    }
}

/** Option list in a separate window: FLAG_SECURE set explicitly (ADR 0009, D1). */
@Composable
private fun AutoLockDialog(
    selected: AutoLockTimeout,
    onSelected: (AutoLockTimeout) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        modifier = Modifier.testTag(SettingsTags.AUTO_LOCK_DIALOG),
        title = { Text(text = stringResource(R.string.settings_auto_lock)) },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                Text(
                    text = stringResource(R.string.settings_auto_lock_explanation),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = VaultTheme.spacing.small),
                )
                AutoLockTimeout.entries.forEach { timeout ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = timeout == selected,
                                    onClick = { onSelected(timeout) },
                                    role = Role.RadioButton,
                                ).padding(vertical = VaultTheme.spacing.small)
                                .testTag(SettingsTags.autoLockOption(timeout)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = timeout == selected, onClick = null)
                        Text(
                            text = stringResource(autoLockLabel(timeout)),
                            modifier = Modifier.padding(start = VaultTheme.spacing.medium),
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(text = stringResource(R.string.action_cancel)) }
        },
    )
}

private fun autoLockLabel(timeout: AutoLockTimeout): Int =
    when (timeout) {
        AutoLockTimeout.IMMEDIATE -> R.string.settings_auto_lock_immediate
        AutoLockTimeout.SECONDS_30 -> R.string.settings_auto_lock_30s
        AutoLockTimeout.MINUTE_1 -> R.string.settings_auto_lock_1m
        AutoLockTimeout.MINUTES_5 -> R.string.settings_auto_lock_5m
    }

/** Current PIN → new PIN → confirmation → re-seal (ADR 0019, D3), inside the settings window. */
@Composable
private fun PinChangeScreen(
    state: PinChangeState,
    onDigit: (Int) -> Unit,
    onBackspace: () -> Unit,
    onCancel: () -> Unit,
) {
    val prompt =
        when (state.step) {
            PinChangeStep.CURRENT -> R.string.settings_pin_change_current
            PinChangeStep.NEW -> R.string.settings_pin_change_new
            PinChangeStep.CONFIRM -> R.string.settings_pin_change_confirm
            PinChangeStep.CHANGING -> R.string.settings_pin_change_changing
        }
    PinEntryLayout(
        icon = VaultIcons.Lock,
        title = stringResource(R.string.settings_change_pin),
        prompt = stringResource(prompt),
        filledDigits = state.filledDigits,
        pinLength = state.pinLength,
        enabled = state.keypadEnabled,
        onDigit = onDigit,
        onBackspace = onBackspace,
        modifier = Modifier.testTag(SettingsTags.PIN_CHANGE),
        status = {
            Column(
                modifier = Modifier.testTag(PinEntryTags.STATUS),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when {
                    state.verifying -> {
                        PinEntryStatusText(text = stringResource(R.string.lock_verifying), isError = false)
                    }

                    state.step == PinChangeStep.CHANGING -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp).testTag(SettingsTags.PIN_CHANGE_PROGRESS),
                                strokeWidth = 2.dp,
                            )
                            PinEntryStatusText(
                                text = stringResource(R.string.settings_pin_change_wait),
                                isError = false,
                                modifier = Modifier.padding(start = VaultTheme.spacing.small),
                            )
                        }
                    }

                    else -> {
                        val error =
                            when (state.error) {
                                PinChangeError.WRONG_PIN -> R.string.lock_wrong_pin
                                PinChangeError.SAME_PIN -> R.string.settings_pin_change_same
                                PinChangeError.MISMATCH -> R.string.setup_mismatch
                                null -> null
                            }
                        if (error != null) PinEntryStatusText(text = stringResource(error), isError = true)
                        if (state.lockoutSeconds > 0) {
                            PinEntryStatusText(
                                text = stringResource(R.string.lock_lockout, formatLockout(state.lockoutSeconds)),
                                isError = true,
                            )
                        }
                    }
                }
            }
        },
        actions = {
            TextButton(onClick = onCancel, enabled = state.canCancel) {
                Text(text = stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun BiometricPinScreen(
    entry: BiometricPinEntry,
    onDigit: (Int) -> Unit,
    onBackspace: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PinEntryLayout(
        icon = VaultIcons.Fingerprint,
        title = stringResource(R.string.settings_biometrics_confirm_title),
        prompt = stringResource(R.string.settings_biometrics_confirm_prompt),
        filledDigits = entry.filledDigits,
        pinLength = entry.pinLength,
        enabled = entry.keypadEnabled,
        onDigit = onDigit,
        onBackspace = onBackspace,
        modifier = modifier.testTag(SettingsTags.BIOMETRIC_PIN),
        status = {
            Column(
                modifier = Modifier.testTag(PinEntryTags.STATUS),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when {
                    entry.verifying -> {
                        PinEntryStatusText(text = stringResource(R.string.lock_verifying), isError = false)
                    }

                    else -> {
                        if (entry.wrongPin) {
                            PinEntryStatusText(text = stringResource(R.string.lock_wrong_pin), isError = true)
                        }
                        if (entry.lockoutSeconds > 0) {
                            PinEntryStatusText(
                                text = stringResource(R.string.lock_lockout, formatLockout(entry.lockoutSeconds)),
                                isError = true,
                            )
                        }
                    }
                }
            }
        },
        actions = {
            TextButton(onClick = onCancel, enabled = !entry.verifying) {
                Text(text = stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier =
            Modifier
                .padding(horizontal = VaultTheme.spacing.medium, vertical = VaultTheme.spacing.small)
                .semantics { heading() },
    )
}

@Composable
private fun Paragraph(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = VaultTheme.spacing.medium, vertical = VaultTheme.spacing.small),
    )
}

@Preview
@Composable
private fun SettingsScreenPreview() {
    VaultTheme {
        SettingsScreen(
            uiState =
                SettingsUiState(
                    biometricAvailable = true,
                    storage = StorageState.Ready(StorageSummary(12, 3, 48_000_000, 9_000_000_000)),
                    version = "0.1.0",
                ),
            onLock = {},
            onBiometricToggled = {},
            onDigit = {},
            onBackspace = {},
            onPinEntryCancelled = {},
            onMessageShown = {},
            onChangePin = {},
            onAutoLockClicked = {},
            onAutoLockSelected = {},
            onAutoLockDismissed = {},
            onOpenLicenses = {},
        )
    }
}
