package dev.myvault.feature.lock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.myvault.R
import dev.myvault.core.designsystem.component.PinEntryLayout
import dev.myvault.core.designsystem.component.PinEntryStatusText
import dev.myvault.core.designsystem.component.PinEntryTags
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.core.session.PinChangeNotice

object LockScreenTags {
    const val ROOT = "lock_screen"
    const val BIOMETRIC = "lock_biometric"
    const val PROGRESS = "lock_progress"
    const val PIN_CHANGE_NOTICE = "lock_pin_change_notice"
}

@Composable
fun LockRoute(viewModel: LockViewModel = viewModel(factory = LockViewModel.Factory)) {
    val uiState by viewModel.uiState.collectAsState()
    val promptCipher by viewModel.biometricPrompt.collectAsState()
    LifecycleResumeEffect(viewModel) {
        viewModel.onResumed()
        onPauseOrDispose {}
    }
    BiometricPromptEffect(
        cipher = promptCipher,
        title = stringResource(R.string.biometric_prompt_unlock_title),
        negativeText = stringResource(R.string.biometric_prompt_use_pin),
        onShown = viewModel::onBiometricPromptShown,
        onSucceeded = viewModel::onBiometricSucceeded,
        onDismissed = viewModel::onBiometricDismissed,
    )
    LockScreen(
        uiState = uiState,
        onDigit = viewModel::onDigit,
        onBackspace = viewModel::onBackspace,
        onBiometric = viewModel::onBiometricRequested,
    )
}

/** Lock screen: PIN, optional biometric button, generic messages; shows no vault content. */
@Composable
fun LockScreen(
    uiState: LockUiState,
    onDigit: (Int) -> Unit,
    onBackspace: () -> Unit,
    onBiometric: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PinEntryLayout(
        icon = VaultIcons.Lock,
        title = stringResource(R.string.lock_title),
        prompt = stringResource(R.string.lock_prompt),
        filledDigits = uiState.filledDigits,
        pinLength = uiState.pinLength,
        enabled = uiState.keypadEnabled,
        onDigit = onDigit,
        onBackspace = onBackspace,
        modifier = modifier.testTag(LockScreenTags.ROOT),
        status = { LockStatus(uiState) },
        actions =
            if (uiState.biometricEnabled) {
                {
                    FilledTonalIconButton(
                        onClick = onBiometric,
                        enabled = !uiState.verifying,
                        modifier = Modifier.size(56.dp).testTag(LockScreenTags.BIOMETRIC),
                    ) {
                        Icon(
                            painter = painterResource(VaultIcons.Fingerprint),
                            contentDescription = stringResource(R.string.lock_use_biometrics),
                        )
                    }
                }
            } else {
                null
            },
    )
}

@Composable
private fun LockStatus(uiState: LockUiState) {
    val modifier = Modifier.testTag(PinEntryTags.STATUS)
    when {
        uiState.verifying -> {
            Row(
                modifier = modifier,
                horizontalArrangement = Arrangement.spacedBy(VaultTheme.spacing.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp).testTag(LockScreenTags.PROGRESS),
                    strokeWidth = 2.dp,
                )
                PinEntryStatusText(text = stringResource(R.string.lock_verifying), isError = false)
            }
        }

        uiState.lockoutSeconds > 0 -> {
            Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
                if (uiState.message == LockMessage.WRONG_PIN) {
                    PinEntryStatusText(text = stringResource(R.string.lock_wrong_pin), isError = true)
                }
                PinEntryStatusText(
                    text = stringResource(R.string.lock_lockout, formatLockout(uiState.lockoutSeconds)),
                    isError = true,
                )
            }
        }

        uiState.message != null -> {
            val text =
                when (uiState.message) {
                    LockMessage.WRONG_PIN -> R.string.lock_wrong_pin
                    LockMessage.GENERIC_ERROR -> R.string.lock_error_generic
                    LockMessage.BIOMETRIC_ERROR -> R.string.lock_biometric_error
                }
            PinEntryStatusText(text = stringResource(text), isError = true, modifier = modifier)
        }

        uiState.pinChangeNotice != null -> {
            val text =
                when (uiState.pinChangeNotice) {
                    PinChangeNotice.IN_PROGRESS -> R.string.lock_pin_change_in_progress
                    PinChangeNotice.COMPLETED -> R.string.lock_pin_change_completed
                    PinChangeNotice.NOT_COMPLETED -> R.string.lock_pin_change_not_completed
                }
            Text(
                text = stringResource(text),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = modifier.testTag(LockScreenTags.PIN_CHANGE_NOTICE),
            )
        }

        uiState.biometricRemoved -> {
            Text(
                text = stringResource(R.string.lock_biometric_removed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = modifier,
            )
        }
    }
}

@Preview(device = "spec:width=411dp,height=891dp")
@Preview(device = "spec:width=891dp,height=411dp")
@Composable
private fun LockScreenPreview() {
    VaultTheme {
        Surface {
            LockScreen(
                uiState = LockUiState(filledDigits = 3, biometricEnabled = true, message = LockMessage.WRONG_PIN),
                onDigit = {},
                onBackspace = {},
                onBiometric = {},
            )
        }
    }
}
