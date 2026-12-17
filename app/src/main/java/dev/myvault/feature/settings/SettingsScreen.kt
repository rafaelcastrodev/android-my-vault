package dev.myvault.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.myvault.R
import dev.myvault.core.designsystem.component.PinEntryLayout
import dev.myvault.core.designsystem.component.PinEntryStatusText
import dev.myvault.core.designsystem.component.PinEntryTags
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.component.VaultTopBar
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.feature.lock.BiometricPromptEffect
import dev.myvault.feature.lock.formatLockout

object SettingsTags {
    const val LOCK_NOW = "settings_lock_now"
    const val BIOMETRICS = "settings_biometrics"
    const val BIOMETRIC_PIN = "settings_biometric_pin"
}

/** Settings that milestone M14 implements; listed so the screen structure is reviewable. */
private val plannedSecurityItems =
    listOf(
        R.string.settings_change_pin,
        R.string.settings_auto_lock,
    )

@Composable
fun SettingsRoute(
    onLock: () -> Unit,
    viewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.Factory),
) {
    val uiState by viewModel.uiState.collectAsState()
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
    SettingsScreen(
        uiState = uiState,
        onLock = onLock,
        onBiometricToggled = viewModel::onBiometricToggled,
        onDigit = viewModel::onDigit,
        onBackspace = viewModel::onBackspace,
        onPinEntryCancelled = viewModel::onPinEntryCancelled,
        onMessageShown = viewModel::onMessageShown,
    )
}

/** Settings (spec RF-11): lock now and biometric toggle; PIN change and auto-lock time are M14. */
@Composable
fun SettingsScreen(
    uiState: SettingsUiState,
    onLock: () -> Unit,
    onBiometricToggled: (Boolean) -> Unit,
    onDigit: (Int) -> Unit,
    onBackspace: () -> Unit,
    onPinEntryCancelled: () -> Unit,
    onMessageShown: () -> Unit,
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
    LaunchedEffect(uiState.message) {
        val message = uiState.message ?: return@LaunchedEffect
        val text =
            when (message) {
                SettingsMessage.BIOMETRIC_ENABLED -> R.string.settings_biometrics_enabled
                SettingsMessage.BIOMETRIC_DISABLED -> R.string.settings_biometrics_disabled
                SettingsMessage.BIOMETRIC_FAILED -> R.string.settings_biometrics_failed
            }
        onMessageShown()
        snackbarHostState.showSnackbar(resources.getString(text))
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
            LazyColumn(modifier = Modifier.widthIn(max = VaultTheme.spacing.contentMaxWidth)) {
                item { SectionHeader(text = stringResource(R.string.settings_section_security)) }
                item {
                    ListItem(
                        onClick = onLock,
                        modifier = Modifier.fillMaxWidth().testTag(SettingsTags.LOCK_NOW),
                        leadingContent = {
                            Icon(painter = painterResource(VaultIcons.Lock), contentDescription = null)
                        },
                        supportingContent = {
                            Text(text = stringResource(R.string.settings_lock_now_summary))
                        },
                    ) {
                        Text(text = stringResource(R.string.settings_lock_now))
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
                items(plannedSecurityItems) { title -> PlannedItem(title = stringResource(title)) }
            }
        }
    }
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
private fun PlannedItem(title: String) {
    ListItem(
        enabled = false,
        supportingContent = { Text(text = stringResource(R.string.settings_coming_soon)) },
    ) {
        Text(text = title)
    }
}

@Preview
@Composable
private fun SettingsScreenPreview() {
    VaultTheme {
        SettingsScreen(
            uiState = SettingsUiState(biometricAvailable = true),
            onLock = {},
            onBiometricToggled = {},
            onDigit = {},
            onBackspace = {},
            onPinEntryCancelled = {},
            onMessageShown = {},
        )
    }
}
