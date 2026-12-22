package dev.myvault.core.designsystem.component

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import dev.myvault.R
import dev.myvault.core.designsystem.theme.VaultTheme

/**
 * Top app bar used by every screen of the unlocked area: title, an optional
 * leading [navigationIcon] (back, cancel selection) and optional trailing actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = { Text(text = title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
    )
}

/** Icon-only action for [VaultTopBar]; [contentDescription] is mandatory for accessibility. */
@Composable
fun VaultTopBarAction(
    @DrawableRes icon: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(painter = painterResource(icon), contentDescription = contentDescription)
    }
}

@Preview
@Composable
private fun VaultTopBarPreview() {
    VaultTheme {
        VaultTopBar(
            title = stringResource(R.string.gallery_title),
            actions = {
                VaultTopBarAction(
                    icon = VaultIcons.Lock,
                    contentDescription = stringResource(R.string.action_lock),
                    onClick = {},
                )
            },
        )
    }
}
