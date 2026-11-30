package com.ahmed.zaghlolremote.tv.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColors = darkColorScheme(
    primary = Color(0xFFE50914),
    secondary = Color(0xFF8B93A7),
    background = Color(0xFF0B0E1A),
    surface = Color(0xFF151A2E),
    onBackground = Color.White,
    onSurface = Color.White
)

@Composable
fun ZaghlolRemoteTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColors, content = content)
}
