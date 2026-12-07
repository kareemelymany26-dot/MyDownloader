package com.me.downloader.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.me.downloader.domain.model.ThemeMode

private val LightColors = lightColorScheme(
    primary = Color(0xFF1E6BFF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E4FF),
    onPrimaryContainer = Color(0xFF001A43),
    secondary = Color(0xFF0FA38E),
    onSecondary = Color.White,
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    error = Color(0xFFDC2626)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF5B9BFF),
    onPrimary = Color(0xFF001C4A),
    primaryContainer = Color(0xFF00327A),
    onPrimaryContainer = Color(0xFFD8E4FF),
    secondary = Color(0xFF22E6C8),
    onSecondary = Color(0xFF003731),
    background = Color(0xFF0A1226),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF111B33),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1B2A4A),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF334155),
    error = Color(0xFFF87171)
)

@Composable
fun MyDownloaderTheme(
    themeMode: ThemeMode,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    MaterialTheme(
        colorScheme = if (isDark) DarkColors else LightColors,
        typography = Typography(),
        content = content
    )
}
