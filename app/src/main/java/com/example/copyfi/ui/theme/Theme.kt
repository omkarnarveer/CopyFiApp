package com.example.copyfi.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = CopyFiBlueDark,
    onPrimary = Color(0xFF001C3A),
    primaryContainer = Color(0xFF153459),
    onPrimaryContainer = Color(0xFFD7E9FF),
    secondary = CopyFiTeal,
    onSecondary = Color(0xFF00211C),
    secondaryContainer = Color(0xFF0B3D36),
    onSecondaryContainer = Color(0xFFA7F5E8),
    background = DarkBackground,
    onBackground = DarkText,
    surface = DarkSurface,
    onSurface = DarkText,
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkSurfaceSoft,
    surfaceContainerHigh = Color(0xFF212F46),
    surfaceVariant = DarkSurfaceSoft,
    onSurfaceVariant = DarkTextMuted,
    outline = DarkOutline,
    outlineVariant = Color(0xFF1E2B3D),
    error = Color(0xFFF87171),
)

private val LightColorScheme = lightColorScheme(
    primary = CopyFiBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3F0FE),
    onPrimaryContainer = Color(0xFF003E78),
    secondary = CopyFiTeal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDF8F3),
    onSecondaryContainer = Color(0xFF005246),
    background = LightBackground,
    onBackground = LightText,
    surface = LightSurface,
    onSurface = LightText,
    surfaceContainerLow = LightSurface,
    surfaceContainer = Color(0xFFF7FAFF),
    surfaceContainerHigh = LightSurfaceSoft,
    surfaceVariant = LightSurfaceSoft,
    onSurfaceVariant = LightTextMuted,
    outline = LightOutline,
    outlineVariant = Color(0xFFE3EAF3),
    error = CopyFiErr,
)

@Composable
fun CopyFiTheme(
    themeMode: String = "system",
    content: @Composable () -> Unit,
) {
    val darkTheme = isCopyFiDarkTheme(themeMode)
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content,
    )
}

@Composable
fun isCopyFiDarkTheme(themeMode: String): Boolean = when (themeMode) {
    "dark" -> true
    "light" -> false
    else -> isSystemInDarkTheme()
}
