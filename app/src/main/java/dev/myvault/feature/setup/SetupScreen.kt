package dev.myvault.feature.setup

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.myvault.R
import dev.myvault.core.designsystem.component.PinEntryLayout
import dev.myvault.core.designsystem.component.PinEntryStatusText
import dev.myvault.core.designsystem.component.PinEntryTags
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.theme.VaultTheme
import dev.myvault.feature.lock.BiometricPromptEffect

object SetupTags {
    const val WARNING = "setup_warning"
    const val ACCEPT_WARNING = "setup_accept_warning"
    const val CREATE_PIN = "setup_create_pin"
    const val CONFIRM_PIN = "setup_confirm_pin"
    const val CREATING = "setup_creating"
    const val OFFER_BIOMETRICS = "setup_offer_biometrics"
    const val ENABLE_BIOMETRICS = "setup_enable_biometrics"
    const val SKIP_BIOMETRICS = "setup_skip_biometrics"
}

@Composable
fun SetupRoute(viewModel: SetupViewModel = viewModel(factory = SetupViewModel.Factory)) {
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
    BackHandler(enabled = uiState.step == SetupStep.CREATE_PIN || uiState.step == SetupStep.CONFIRM_PIN) {
        viewModel.onBack()
    }
    SetupScreen(
        uiState = uiState,
        onAcceptWarning = viewModel::onWarningAccepted,
        onDigit = viewModel::onDigit,
        onBackspace = viewModel::onBackspace,
        onBack = viewModel::onBack,
        onEnableBiometrics = viewModel::onEnableBiometrics,
        onSkipBiometrics = viewModel::onSkipBiometrics,
    )
}

/** First access (spec RF-01, ADR 0009 D1). */
@Composable
fun SetupScreen(
    uiState: SetupUiState,
    onAcceptWarning: () -> Unit,
    onDigit: (Int) -> Unit,
    onBackspace: () -> Unit,
    onBack: () -> Unit,
    onEnableBiometrics: () -> Unit,
    onSkipBiometrics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (uiState.step) {
        SetupStep.WARNING -> {
            MessageStep(
                icon = VaultIcons.Lock,
                title = stringResource(R.string.setup_warning_title),
                paragraphs =
                    listOf(
                        stringResource(R.string.setup_warning_body),
                        stringResource(R.string.setup_warning_loss),
                    ),
                modifier = modifier.testTag(SetupTags.WARNING),
            ) {
                Button(onClick = onAcceptWarning, modifier = Modifier.testTag(SetupTags.ACCEPT_WARNING)) {
                    Text(text = stringResource(R.string.setup_warning_accept))
                }
            }
        }

        SetupStep.CREATE_PIN, SetupStep.CONFIRM_PIN -> {
            val creating = uiState.step == SetupStep.CREATE_PIN
            PinEntryLayout(
                icon = VaultIcons.Lock,
                title = stringResource(if (creating) R.string.setup_create_title else R.string.setup_confirm_title),
                prompt = stringResource(if (creating) R.string.setup_create_prompt else R.string.setup_confirm_prompt),
                filledDigits = uiState.filledDigits,
                pinLength = uiState.pinLength,
                onDigit = onDigit,
                onBackspace = onBackspace,
                modifier = modifier.testTag(if (creating) SetupTags.CREATE_PIN else SetupTags.CONFIRM_PIN),
                status = {
                    val message =
                        when (uiState.message) {
                            SetupMessage.PIN_MISMATCH -> R.string.setup_mismatch
                            SetupMessage.CREATE_FAILED -> R.string.setup_error
                            else -> null
                        }
                    if (message != null) {
                        PinEntryStatusText(
                            text = stringResource(message),
                            isError = true,
                            modifier = Modifier.testTag(PinEntryTags.STATUS),
                        )
                    }
                },
                actions = {
                    TextButton(onClick = onBack) { Text(text = stringResource(R.string.setup_back)) }
                },
            )
        }

        SetupStep.CREATING -> {
            CreatingStep(modifier = modifier)
        }

        SetupStep.OFFER_BIOMETRICS, SetupStep.ENROLLING -> {
            val enrolling = uiState.step == SetupStep.ENROLLING
            MessageStep(
                icon = VaultIcons.Fingerprint,
                title = stringResource(R.string.setup_biometric_title),
                paragraphs = listOf(stringResource(R.string.setup_biometric_body)),
                error =
                    if (uiState.message == SetupMessage.BIOMETRIC_FAILED) {
                        stringResource(R.string.setup_biometric_error)
                    } else {
                        null
                    },
                modifier = modifier.testTag(SetupTags.OFFER_BIOMETRICS),
            ) {
                Button(
                    onClick = onEnableBiometrics,
                    enabled = !enrolling,
                    modifier = Modifier.testTag(SetupTags.ENABLE_BIOMETRICS),
                ) {
                    Text(text = stringResource(R.string.setup_biometric_enable))
                }
                TextButton(
                    onClick = onSkipBiometrics,
                    enabled = !enrolling,
                    modifier = Modifier.testTag(SetupTags.SKIP_BIOMETRICS),
                ) {
                    Text(text = stringResource(R.string.setup_biometric_skip))
                }
            }
        }
    }
}

@Composable
private fun MessageStep(
    @DrawableRes icon: Int,
    title: String,
    paragraphs: List<String>,
    modifier: Modifier = Modifier,
    error: String? = null,
    actions: @Composable () -> Unit,
) {
    val spacing = VaultTheme.spacing
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(spacing.large),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = spacing.contentMaxWidth).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.medium),
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            paragraphs.forEach { paragraph ->
                Text(
                    text = paragraph,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(spacing.small),
            ) {
                actions()
            }
        }
    }
}

@Composable
private fun CreatingStep(modifier: Modifier = Modifier) {
    val spacing = VaultTheme.spacing
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(spacing.large)
                .testTag(SetupTags.CREATING),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = spacing.contentMaxWidth).semantics { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.medium),
        ) {
            CircularProgressIndicator()
            Text(
                text = stringResource(R.string.setup_creating_title),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.setup_creating_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Preview
@Composable
private fun SetupWarningPreview() {
    VaultTheme {
        Surface {
            SetupScreen(
                uiState = SetupUiState(),
                onAcceptWarning = {},
                onDigit = {},
                onBackspace = {},
                onBack = {},
                onEnableBiometrics = {},
                onSkipBiometrics = {},
            )
        }
    }
}

@Preview
@Composable
private fun SetupCreatingPreview() {
    VaultTheme { Surface { CreatingStep() } }
}
