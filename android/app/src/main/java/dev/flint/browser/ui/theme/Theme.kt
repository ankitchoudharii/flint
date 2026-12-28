package dev.flint.browser.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import dev.flint.browser.data.ThemeMode

// Flint brand: a struck-spark amber on calm charcoal. Used when dynamic color is off.
val SparkAmber = Color(0xFFFFA726)
val SparkAmberDark = Color(0xFFFFB74D)
val EmberDeep = Color(0xFFB45309)
val Charcoal = Color(0xFF161A21)
val CharcoalLight = Color(0xFF212630)

private val LightColors = lightColorScheme(
    primary = EmberDeep,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE0B2),
    onPrimaryContainer = Color(0xFF2B1700),
    secondary = Color(0xFF6D5B4B),
    onSecondary = Color.White,
    surface = Color(0xFFFFFBFE),
    onSurface = Color(0xFF1C1B1F),
    surfaceVariant = Color(0xFFEFE5DC),
    onSurfaceVariant = Color(0xFF4E453D),
    background = Color(0xFFFFFBFE),
    onBackground = Color(0xFF1C1B1F),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
)

private val DarkColors = darkColorScheme(
    primary = SparkAmberDark,
    onPrimary = Color(0xFF472A00),
    primaryContainer = Color(0xFF653E00),
    onPrimaryContainer = Color(0xFFFFE0B2),
    secondary = Color(0xFFDBC3AE),
    onSecondary = Color(0xFF3C2E21),
    surface = Charcoal,
    onSurface = Color(0xFFE6E1E5),
    surfaceVariant = CharcoalLight,
    onSurfaceVariant = Color(0xFFD0C4B8),
    background = Charcoal,
    onBackground = Color(0xFFE6E1E5),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
)

/**
 * Flint's theme. Resolves [ThemeMode] (system/light/dark) to a dark-or-light scheme,
 * and — when [dynamicColor] is on and the device supports it (Android 12+) — pulls the
 * whole palette from the user's wallpaper via Material You, exactly like Brave/Chrome.
 * Falls back to the branded Flint scheme when dynamic color is off or unavailable.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlintTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = true,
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