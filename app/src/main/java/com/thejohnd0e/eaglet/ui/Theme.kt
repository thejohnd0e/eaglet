package com.thejohnd0e.eaglet.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** The palette. The app is always dark. */
private val EagletColors = darkColorScheme(
    primary = Color(0xFFA2D9FF),
    onPrimary = Color(0xFF18191C),
    background = Color(0xFF18191C),
    onBackground = Color(0xFFF7F8FA),
    surface = Color(0xFF18191C),
    onSurface = Color(0xFFF7F8FA),
    surfaceVariant = Color(0xFF262930),
    onSurfaceVariant = Color(0xFFB7BBC5),
    error = Color(0xFFFFB1AD),
    secondary = Color(0xFFA2D9FF),
    onSecondary = Color(0xFF18191C),
    secondaryContainer = Color(0xFF254259),
    onSecondaryContainer = Color(0xFFA2D9FF),
    primaryContainer = Color(0xFF254259),
    onPrimaryContainer = Color(0xFFA2D9FF),
    surfaceContainerLowest = Color(0xFF0F1012),
    surfaceContainerLow = Color(0xFF262930),
    surfaceContainer = Color(0xFF1F2126),
    surfaceContainerHigh = Color(0xFF262930),
    surfaceContainerHighest = Color(0xFF30343C),
    surfaceTint = Color(0xFFA2D9FF),
    outline = Color(0xFF8290A0),
    outlineVariant = Color(0xFF3A3F48),
)

@Composable
fun EagletTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = EagletColors, content = content)
}
