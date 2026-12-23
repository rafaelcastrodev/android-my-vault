package dev.myvault.feature.export

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import dev.myvault.R
import dev.myvault.core.designsystem.component.VaultIcons
import dev.myvault.feature.folders.securePopup

/** One entry of [MediaActionsMenu]. */
class MediaAction(
    val label: String,
    val tag: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * "Mais ações" of the selected or open media (ADR 0021): the actions that do
 * not fit the bar. A popup is a separate window, so FLAG_SECURE is set on it.
 */
@Composable
fun MediaActionsMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    actions: List<MediaAction>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
) {
    Box {
        IconButton(onClick = { onExpandedChange(true) }, enabled = enabled, modifier = modifier) {
            Icon(
                painter = painterResource(VaultIcons.MoreVert),
                contentDescription = stringResource(R.string.media_actions_menu),
                tint = tint,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            properties = securePopup,
        ) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    enabled = action.enabled,
                    onClick = {
                        onExpandedChange(false)
                        action.onClick()
                    },
                    modifier = Modifier.testTag(action.tag),
                )
            }
        }
    }
}
