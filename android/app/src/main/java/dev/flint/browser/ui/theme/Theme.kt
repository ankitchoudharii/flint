package dev.flint.browser.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import dev.flint.browser.data.ThemeMode

// Brave Leo / Nala-inspired palette: signature coral-orange (#FB542B) & indigo (#4C54D2)
// on deep charcoal-slate surfaces.
val BraveOrange = Color(0xFFFB542B)
val BraveOrangeLight = Color(0xFFFF7654)
val BraveOrangeDeep = Color(0xFFE34019)
val BravePurple = Color(0xFF4C54D2)
val BravePurpleLight = Color(0xFF8C92EC)

val Charcoal = Color(0xFF121417)
val CharcoalSurface = Color(0xFF1A1D23)
val CharcoalElevated = Color(0xFF252932)
val CharcoalHighest = Color(0xFF2B303B)

private val LightColors = lightColorScheme(
    primary = BraveOrangeDeep,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE5DE),
    onPrimaryContainer = Color(0xFF410E00),
    secondary = BravePurple,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8E9FA),
    onSecondaryContainer = Color(0xFF181D66),
    surface = Color(0xFFF8F9FA),
    onSurface = Color(0xFF181A1F),
    surfaceVariant = Color(0xFFE8EAEE),
    onSurfaceVariant = Color(0xFF5E6573),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F5F7),
    surfaceContainer = Color(0xFFEEEFF2),
    surfaceContainerHigh = Color(0xFFE8EAEE),
    surfaceContainerHighest = Color(0xFFE2E4E9),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF181A1F),
    outline = Color(0xFF8C93A1),
    outlineVariant = Color(0xFFD5D8DF),
    error = Color(0xFFD93025),
    onError = Color.White,
)

private val DarkColors = darkColorScheme(
    primary = BraveOrange,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF4A1D12),
    onPrimaryContainer = Color(0xFFFFDAD1),
    secondary = BravePurpleLight,
    onSecondary = Color(0xFF14184E),
    secondaryContainer = Color(0xFF282D5C),
    onSecondaryContainer = Color(0xFFE0E2FF),
    surface = CharcoalSurface,
    onSurface = Color(0xFFF0F2F5),
    surfaceVariant = CharcoalElevated,
    onSurfaceVariant = Color(0xFFA2A9B4),
    surfaceContainerLowest = Color(0xFF0D0F12),
    surfaceContainerLow = Color(0xFF171A20),
    surfaceContainer = Color(0xFF1F232B),
    surfaceContainerHigh = CharcoalElevated,
    surfaceContainerHighest = CharcoalHighest,
    background = Charcoal,
    onBackground = Color(0xFFF0F2F5),
    outline = Color(0xFF6B7280),
    outlineVariant = Color(0xFF343A46),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF4A0005),
)

/**
 * Flint's theme. Resolves [ThemeMode] (system/light/dark) to a Brave-inspired
 * dark-or-light scheme, or — when [dynamicColor] is enabled on Android 12+ —
 * pulls the palette from the user's wallpaper via Material You.
 */
@Composable
fun FlintTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val colorScheme: ColorScheme = when {
        dynamicColor && darkTheme -> dynamicDarkColorScheme(context)
        dynamicColor -> dynamicLightColorScheme(context)
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}
