package dev.myvault.feature.lock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.window.core.layout.WindowSizeClass
import dev.myvault.R
import dev.myvault.core.designsystem.component.PinDots
import dev.myvault.core.designsystem.component.PinInputDefaults
import dev.myvault.core.designsystem.component.PinPad
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.theme.VaultTheme

object LockScreenTags {
    const val ROOT = "lock_screen"
}

@Composable
fun LockRoute(
    onUnlocked: () -> Unit,
    viewModel: LockViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    LockScreen(
        uiState = uiState,
        // The digit value is intentionally dropped: M1 does not verify the PIN.
        onDigit = { if (viewModel.onDigitEntered()) onUnlocked() },
        onBackspace = viewModel::onBackspace,
    )
}

/** Lock screen. Shows no vault content; side-by-side layout when the window height is compact. */
@Composable
fun LockScreen(
    uiState: LockUiState,
    onDigit: (Int) -> Unit,
    onBackspace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
    val compactHeight = !sizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)
    val spacing = VaultTheme.spacing
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(spacing.medium)
                .testTag(LockScreenTags.ROOT),
        contentAlignment = Alignment.Center,
    ) {
        if (compactHeight) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(spacing.extraLarge),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LockHeader(uiState = uiState)
                PinPad(
                    onDigit = onDigit,
                    onBackspace = onBackspace,
                    keySize = PinInputDefaults.CompactKeySize,
                )
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(spacing.extraLarge),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                LockHeader(uiState = uiState)
                PinPad(onDigit = onDigit, onBackspace = onBackspace)
            }
        }
    }
}

@Composable
private fun LockHeader(uiState: LockUiState) {
    val spacing = VaultTheme.spacing
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.medium),
    ) {
        Icon(
            painter = painterResource(VaultIcons.Lock),
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(R.string.lock_title),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = stringResource(R.string.lock_prompt),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        PinDots(filled = uiState.filledDigits, length = uiState.pinLength)
    }
}

@Preview(device = "spec:width=411dp,height=891dp")
@Preview(device = "spec:width=891dp,height=411dp")
@Composable
private fun LockScreenPreview() {
    VaultTheme {
        Surface {
            LockScreen(uiState = LockUiState(filledDigits = 3), onDigit = {}, onBackspace = {})
        }
    }
}
