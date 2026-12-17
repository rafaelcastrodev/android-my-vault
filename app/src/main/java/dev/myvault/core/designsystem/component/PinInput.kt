package dev.myvault.core.designsystem.component

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.myvault.R
import dev.myvault.core.designsystem.theme.VaultTheme

object PinInputDefaults {
    /** PIN length fixed by ADR 0003. */
    const val PIN_LENGTH = 6

    val KeySize: Dp = 72.dp

    /** Key size for windows with compact height (phone in landscape). */
    val CompactKeySize: Dp = 56.dp
}

object PinInputTags {
    const val DOTS = "pin_dots"
    const val BACKSPACE = "pin_key_backspace"

    fun digit(value: Int): String = "pin_key_$value"
}

/**
 * Shows how many digits were typed, never which ones. The accessibility description also
 * reports only the count.
 */
@Composable
fun PinDots(
    filled: Int,
    modifier: Modifier = Modifier,
    length: Int = PinInputDefaults.PIN_LENGTH,
) {
    val description = stringResource(R.string.pin_dots_description, filled, length)
    Row(
        modifier =
            modifier
                .testTag(PinInputTags.DOTS)
                .semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(VaultTheme.spacing.medium),
    ) {
        repeat(length) { index ->
            val color = MaterialTheme.colorScheme.primary
            val dotModifier = Modifier.size(14.dp)
            if (index < filled) {
                Surface(modifier = dotModifier, shape = CircleShape, color = color) {}
            } else {
                Box(modifier = dotModifier.border(width = 2.dp, color = color, shape = CircleShape))
            }
        }
    }
}

/**
 * Numeric keypad (1-9, 0 and backspace). Stateless: the caller owns the entered digits and
 * must not keep them longer than the verification needs.
 */
@Composable
fun PinPad(
    onDigit: (Int) -> Unit,
    onBackspace: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    keySize: Dp = PinInputDefaults.KeySize,
) {
    val rows = listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9))
    val spacing = VaultTheme.spacing
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(spacing.small),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.large)) {
                row.forEach { digit ->
                    DigitKey(digit = digit, onDigit = onDigit, enabled = enabled, size = keySize)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(spacing.large)) {
            Box(modifier = Modifier.size(keySize))
            DigitKey(digit = 0, onDigit = onDigit, enabled = enabled, size = keySize)
            PadKey(
                onClick = onBackspace,
                enabled = enabled,
                size = keySize,
                modifier = Modifier.testTag(PinInputTags.BACKSPACE),
            ) {
                Icon(
                    painter = painterResource(VaultIcons.Backspace),
                    contentDescription = stringResource(R.string.pin_backspace),
                )
            }
        }
    }
}

@Composable
private fun DigitKey(
    digit: Int,
    onDigit: (Int) -> Unit,
    enabled: Boolean,
    size: Dp,
) {
    PadKey(
        onClick = { onDigit(digit) },
        enabled = enabled,
        size = size,
        modifier = Modifier.testTag(PinInputTags.digit(digit)),
    ) {
        Text(text = digit.toString(), style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
private fun PadKey(
    onClick: () -> Unit,
    enabled: Boolean,
    size: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(size),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

@Preview
@Composable
private fun PinInputPreview() {
    VaultTheme {
        Surface {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PinDots(filled = 2)
                PinPad(onDigit = {}, onBackspace = {})
            }
        }
    }
}
