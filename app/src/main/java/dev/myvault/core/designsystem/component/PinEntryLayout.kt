package dev.myvault.core.designsystem.component

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.window.core.layout.WindowSizeClass
import dev.myvault.core.designsystem.theme.VaultTheme

object PinEntryTags {
    const val STATUS = "pin_entry_status"
}

/**
 * Full-screen PIN entry shared by the lock screen, first access and
 * settings: icon, title, prompt, dots, a status line (error, progress or
 * delay) and the keypad, with optional [actions] below. Header and keypad sit
 * side by side when the window height is compact. Shows no vault content.
 */
@Composable
fun PinEntryLayout(
    @DrawableRes icon: Int,
    title: String,
    prompt: String,
    filledDigits: Int,
    onDigit: (Int) -> Unit,
    onBackspace: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    pinLength: Int = PinInputDefaults.PIN_LENGTH,
    status: (@Composable () -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    val sizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
    val compactHeight = !sizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)
    val spacing = VaultTheme.spacing
    val header =
        @Composable {
            PinEntryHeader(
                icon = icon,
                title = title,
                prompt = prompt,
                filledDigits = filledDigits,
                pinLength = pinLength,
                status = status,
                actions = actions,
            )
        }
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(spacing.medium),
        contentAlignment = Alignment.Center,
    ) {
        if (compactHeight) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(spacing.extraLarge),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                header()
                PinPad(
                    onDigit = onDigit,
                    onBackspace = onBackspace,
                    enabled = enabled,
                    keySize = PinInputDefaults.CompactKeySize,
                )
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(spacing.large),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                header()
                PinPad(onDigit = onDigit, onBackspace = onBackspace, enabled = enabled)
            }
        }
    }
}

@Composable
private fun PinEntryHeader(
    @DrawableRes icon: Int,
    title: String,
    prompt: String,
    filledDigits: Int,
    pinLength: Int,
    status: (@Composable () -> Unit)?,
    actions: (@Composable () -> Unit)?,
) {
    val spacing = VaultTheme.spacing
    Column(
        modifier = Modifier.widthIn(max = 320.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.small),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = prompt,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        PinDots(filled = filledDigits, length = pinLength, modifier = Modifier.padding(vertical = spacing.small))
        // Fixed height so messages do not move the keypad.
        Box(
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            contentAlignment = Alignment.Center,
        ) {
            status?.invoke()
        }
        actions?.invoke()
    }
}

/** Status line text for [PinEntryLayout]: error color when [isError]. */
@Composable
fun PinEntryStatusText(
    text: String,
    isError: Boolean,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}

@Preview(device = "spec:width=411dp,height=891dp")
@Preview(device = "spec:width=891dp,height=411dp")
@Composable
private fun PinEntryLayoutPreview() {
    VaultTheme {
        Surface {
            PinEntryLayout(
                icon = VaultIcons.Lock,
                title = "Vault bloqueado",
                prompt = "Digite seu PIN",
                filledDigits = 3,
                onDigit = {},
                onBackspace = {},
                status = { PinEntryStatusText(text = "PIN incorreto", isError = true) },
            )
        }
    }
}
