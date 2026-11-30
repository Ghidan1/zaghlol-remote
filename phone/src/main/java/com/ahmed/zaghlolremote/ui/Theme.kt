package com.ahmed.zaghlolremote.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Zaghlol Player-style dark theme: deep slate-navy background, neutral
 * button surfaces with subtle borders, white text, ONE restrained teal
 * accent for the OK button and primary actions only.
 *
 * v2.0.3 — the old theme used Netflix red (0xFFE50914) as the primary, so
 * every button was a bright red disc and the chevron glyphs rendered blue
 * on top of it. Ahmed rightly called the colours awful. No red fills
 * anywhere now; red survives only as a soft error *text* colour.
 */
val TealAccent = Color(0xFF14B8A6)
val TealDarkText = Color(0xFF042F2E)
val DpadSurface = Color(0xFF232E45)
val ButtonBorder = Color(0xFF2C3A52)
val ConnectedGreen = Color(0xFF22C55E)
val DisconnectedRed = Color(0xFFF87171)

private val DarkColors = darkColorScheme(
    primary = TealAccent,
    onPrimary = TealDarkText,
    primaryContainer = Color(0xFF0F766E),
    onPrimaryContainer = Color(0xFFCCFBF1),
    secondary = Color(0xFF94A3B8),
    onSecondary = Color(0xFF0F172A),
    background = Color(0xFF0F1420),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF1A2233),
    onSurface = Color(0xFFE2E8F0),
    surfaceVariant = DpadSurface,
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = ButtonBorder,
    error = DisconnectedRed,
    onError = Color(0xFF450A0A)
)

@Composable
fun ZaghlolRemoteTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColors, content = content)
}
