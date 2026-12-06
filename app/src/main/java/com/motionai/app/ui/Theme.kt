package com.motionai.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Dark = darkColorScheme(
    primary = Color.White, onPrimary = Color.Black, secondary = Color(0xFFD0D0D0), onSecondary = Color.Black,
    background = Color.Black, onBackground = Color.White,
    surface = Color(0xFF0F0F10), onSurface = Color.White,
    surfaceVariant = Color(0xFF1A1A1C), onSurfaceVariant = Color(0xFF9B9BA1),
    outline = Color(0xFF2C2C2E), outlineVariant = Color(0xFF232325), error = Color(0xFFE5736B),
)
private val Light = lightColorScheme(
    primary = Color.Black, onPrimary = Color.White, secondary = Color(0xFF3A3A3C), onSecondary = Color.White,
    background = Color.White, onBackground = Color.Black,
    surface = Color(0xFFFAFAFA), onSurface = Color.Black,
    surfaceVariant = Color(0xFFF2F2F4), onSurfaceVariant = Color(0xFF6B6B70),
    outline = Color(0xFFE2E2E5), outlineVariant = Color(0xFFEDEDEF), error = Color(0xFFB3261E),
)

@Composable
fun MotionTheme(mode: String, content: @Composable () -> Unit) {
    val dark = when (mode) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
