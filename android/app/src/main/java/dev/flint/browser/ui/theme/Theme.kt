package dev.flint.browser.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Flint brand: a struck-spark amber on calm charcoal.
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

@Composable
fun FlintTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}