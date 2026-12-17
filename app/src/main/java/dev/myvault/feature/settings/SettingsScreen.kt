package dev.myvault.feature.settings

import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import dev.myvault.R
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.core.designsystem.component.VaultTopBar
import dev.myvault.core.designsystem.theme.VaultTheme

object SettingsTags {
    const val LOCK_NOW = "settings_lock_now"
}

/** Settings that later milestones implement; listed so the screen structure is reviewable. */
private val plannedSecurityItems =
    listOf(
        R.string.settings_change_pin,
        R.string.settings_biometrics,
        R.string.settings_auto_lock,
    )

@Composable
fun SettingsRoute(onLock: () -> Unit) {
    SettingsScreen(onLock = onLock)
}

/** Settings (spec RF-11). Only "lock now" works in M1; the rest arrive in M4 and M14. */
@Composable
fun SettingsScreen(
    onLock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier,
        topBar = { VaultTopBar(title = stringResource(R.string.settings_title)) },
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
                items(plannedSecurityItems) { title -> PlannedItem(title = stringResource(title)) }
            }
        }
    }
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
    VaultTheme { SettingsScreen(onLock = {}) }
}
