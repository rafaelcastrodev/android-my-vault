package dev.myvault.core.designsystem.component

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.myvault.R
import dev.myvault.core.designsystem.theme.VaultTheme

/** Test tags of the status components, shared with instrumented tests. */
object StatusStateTags {
    const val EMPTY = "status_empty"
    const val LOADING = "status_loading"
    const val ERROR = "status_error"
}

/**
 * Centered message for screens with nothing to show. [action] is an optional call to action
 * (for example a button); it is rendered below the message.
 */
@Composable
fun EmptyState(
    @DrawableRes icon: Int,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    StatusLayout(modifier = modifier.testTag(StatusStateTags.EMPTY)) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        StatusTexts(title = title, message = message)
        action?.invoke()
    }
}

/** Indeterminate progress for content that is being prepared. */
@Composable
fun LoadingState(modifier: Modifier = Modifier) {
    val description = stringResource(R.string.status_loading)
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .testTag(StatusStateTags.LOADING)
                .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator()
    }
}

/**
 * Generic, recoverable error. [message] must not contain internal details (paths, exception
 * text, identifiers): spec RF-02 and section 2.5.
 */
@Composable
fun ErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.status_error_title),
) {
    StatusLayout(
        modifier =
            modifier
                .testTag(StatusStateTags.ERROR)
                .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Icon(
            painter = painterResource(VaultIcons.Error),
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.error,
        )
        StatusTexts(title = title, message = message)
        FilledTonalButton(onClick = onRetry) {
            Text(text = stringResource(R.string.action_retry))
        }
    }
}

@Composable
private fun StatusLayout(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val spacing = VaultTheme.spacing
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(spacing.large),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = spacing.contentMaxWidth),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.medium),
        ) {
            content()
        }
    }
}

@Composable
private fun StatusTexts(
    title: String,
    message: String,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(VaultTheme.spacing.small),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Preview
@Composable
private fun EmptyStatePreview() {
    VaultTheme {
        Surface {
            EmptyState(
                icon = VaultIcons.Gallery,
                title = stringResource(R.string.gallery_empty_title),
                message = stringResource(R.string.gallery_empty_message),
            )
        }
    }
}

@Preview
@Composable
private fun LoadingStatePreview() {
    VaultTheme { Surface { LoadingState() } }
}

@Preview
@Composable
private fun ErrorStatePreview() {
    VaultTheme {
        Surface {
            ErrorState(message = stringResource(R.string.status_error_message), onRetry = {})
        }
    }
}
