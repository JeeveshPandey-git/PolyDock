package com.polydock.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Colors = darkColorScheme(
    primary = Color(0xFF6CB6FF),
    onPrimary = Color(0xFF00325A),
    secondaryContainer = Color(0xFF233B52),
    onSecondaryContainer = Color(0xFFD1E6FF),
    background = Color(0xFF101418),
    surface = Color(0xFF101418),
    surfaceContainerHighest = Color(0xFF232A32),
)

@Composable
fun PolyDockTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
