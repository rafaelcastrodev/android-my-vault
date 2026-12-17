package dev.myvault.core.designsystem.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Spacing scale shared by every screen; use these instead of literal dp values. */
data class VaultSpacing(
    val extraSmall: Dp = 4.dp,
    val small: Dp = 8.dp,
    val medium: Dp = 16.dp,
    val large: Dp = 24.dp,
    val extraLarge: Dp = 32.dp,
    /** Upper bound for single-column content (forms, empty states) on wide windows. */
    val contentMaxWidth: Dp = 480.dp,
)

private val LocalVaultSpacing = staticCompositionLocalOf { VaultSpacing() }

/** App theme. Dark only (spec section 5); there is no light scheme yet. */
@Composable
fun VaultTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalVaultSpacing provides VaultSpacing()) {
        MaterialTheme(
            colorScheme = VaultDarkColorScheme,
            typography = Typography(),
            content = content,
        )
    }
}

/** Accessors for design tokens that Material does not cover. */
object VaultTheme {
    val spacing: VaultSpacing
        @Composable get() = LocalVaultSpacing.current
}
