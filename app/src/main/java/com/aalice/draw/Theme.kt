package com.aalice.draw

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Dark = darkColorScheme(
    primary = Color(0xFF9CB8FF),
    onPrimary = Color(0xFF0E1220),
    secondary = Color(0xFFFFC857),
    background = Color(0xFF12131A),
    surface = Color(0xFF1C1E28),
    surfaceVariant = Color(0xFF252836),
    onBackground = Color(0xFFECEEF5),
    onSurface = Color(0xFFECEEF5),
    error = Color(0xFFFF7B7B),
)

@Composable
fun AaaliceTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Dark, content = content)
}
