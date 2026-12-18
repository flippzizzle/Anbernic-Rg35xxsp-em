package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val StudioDarkColorScheme =
  darkColorScheme(
    primary = AccentCyan,
    onPrimary = WorkbenchBg,
    primaryContainer = ColorTokens.PrimaryContainer,
    onPrimaryContainer = AccentCyan,
    secondary = AccentAmber,
    onSecondary = WorkbenchBg,
    tertiary = AccentEmerald,
    background = WorkbenchBg,
    onBackground = WorkbenchTextPrimary,
    surface = WorkbenchSurface,
    onSurface = WorkbenchTextPrimary,
    surfaceVariant = WorkbenchSurfaceElevated,
    onSurfaceVariant = WorkbenchTextSecondary,
    outline = WorkbenchBorder,
    error = AccentRose,
  )

private object ColorTokens {
  val PrimaryContainer = androidx.compose.ui.graphics.Color(0xFF0C2D48)
}

@Composable
fun SpAppLabTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = StudioDarkColorScheme,
    typography = Typography,
    content = content,
  )
}
