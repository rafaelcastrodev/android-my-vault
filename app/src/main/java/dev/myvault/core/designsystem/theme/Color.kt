package dev.myvault.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color

// Fixed palette: dynamic (wallpaper-based) color is intentionally not used so the
// app looks the same regardless of system theming.
private val Blue80 = Color(0xFF9CCAFF)
private val Blue20 = Color(0xFF003258)
private val Blue30 = Color(0xFF00497D)
private val Blue90 = Color(0xFFD0E4FF)
private val Slate80 = Color(0xFFBBC7DB)
private val Slate20 = Color(0xFF253140)
private val Slate30 = Color(0xFF3B4858)
private val Slate90 = Color(0xFFD7E3F7)
private val Teal80 = Color(0xFF8BD1E6)
private val Teal20 = Color(0xFF003641)
private val Teal30 = Color(0xFF004E5D)
private val Teal90 = Color(0xFFB2EBFF)
private val Red80 = Color(0xFFFFB4AB)
private val Red20 = Color(0xFF690005)
private val Red30 = Color(0xFF93000A)
private val Red90 = Color(0xFFFFDAD6)
private val Neutral4 = Color(0xFF0E1114)
private val Neutral6 = Color(0xFF121518)
private val Neutral10 = Color(0xFF1A1C1F)
private val Neutral12 = Color(0xFF1E2023)
private val Neutral17 = Color(0xFF282A2D)
private val Neutral22 = Color(0xFF333538)
private val Neutral24 = Color(0xFF38393C)
private val Neutral90 = Color(0xFFE2E2E6)
private val NeutralVariant30 = Color(0xFF42474E)
private val NeutralVariant60 = Color(0xFF8C9199)
private val NeutralVariant80 = Color(0xFFC2C7CF)

internal val VaultDarkColorScheme: ColorScheme =
    darkColorScheme(
        primary = Blue80,
        onPrimary = Blue20,
        primaryContainer = Blue30,
        onPrimaryContainer = Blue90,
        secondary = Slate80,
        onSecondary = Slate20,
        secondaryContainer = Slate30,
        onSecondaryContainer = Slate90,
        tertiary = Teal80,
        onTertiary = Teal20,
        tertiaryContainer = Teal30,
        onTertiaryContainer = Teal90,
        error = Red80,
        onError = Red20,
        errorContainer = Red30,
        onErrorContainer = Red90,
        background = Neutral6,
        onBackground = Neutral90,
        surface = Neutral6,
        onSurface = Neutral90,
        surfaceVariant = NeutralVariant30,
        onSurfaceVariant = NeutralVariant80,
        outline = NeutralVariant60,
        outlineVariant = NeutralVariant30,
        surfaceContainerLowest = Neutral4,
        surfaceContainerLow = Neutral10,
        surfaceContainer = Neutral12,
        surfaceContainerHigh = Neutral17,
        surfaceContainerHighest = Neutral22,
        surfaceBright = Neutral24,
        surfaceDim = Neutral6,
    )
