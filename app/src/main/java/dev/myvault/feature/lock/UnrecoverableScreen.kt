package dev.myvault.feature.lock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.myvault.R
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.theme.VaultTheme

object UnrecoverableTags {
    const val ROOT = "unrecoverable_screen"
    const val DATABASE_MESSAGE = "unrecoverable_database_message"
}

enum class UnrecoverableReason {
    /** Slot or key unusable (ADR 0009, D6). */
    KEYS,

    /** The slot opened but the database file is damaged (ADR 0020, D5). */
    DATABASE_UNREADABLE,
}

/**
 * Blocking screen for vault states that cannot be opened on this device
 * (ADR 0009, D6), or whose database is damaged although the PIN was
 * accepted (ADR 0020, D5). Generic message, no internal details and no
 * action: in particular, no way to erase the vault from here.
 */
@Composable
fun UnrecoverableScreen(
    modifier: Modifier = Modifier,
    reason: UnrecoverableReason = UnrecoverableReason.KEYS,
) {
    val database = reason == UnrecoverableReason.DATABASE_UNREADABLE
    val spacing = VaultTheme.spacing
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(spacing.large)
                .testTag(UnrecoverableTags.ROOT),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = spacing.contentMaxWidth),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.medium),
        ) {
            Icon(
                painter = painterResource(VaultIcons.Error),
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.error,
            )
            Text(
                text =
                    stringResource(
                        if (database) R.string.unrecoverable_database_title else R.string.unrecoverable_title,
                    ),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text =
                    stringResource(
                        if (database) R.string.unrecoverable_database_message else R.string.unrecoverable_message,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = if (database) Modifier.testTag(UnrecoverableTags.DATABASE_MESSAGE) else Modifier,
            )
        }
    }
}

@Preview
@Composable
private fun UnrecoverableScreenPreview() {
    VaultTheme { Surface { UnrecoverableScreen() } }
}

@Preview
@Composable
private fun DatabaseUnreadableScreenPreview() {
    VaultTheme { Surface { UnrecoverableScreen(reason = UnrecoverableReason.DATABASE_UNREADABLE) } }
}
