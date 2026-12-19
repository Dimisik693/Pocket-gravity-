package com.pocketgravity.ide.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val NeonGreen = Color(0xFF39FF14)
val NeonRed = Color(0xFFFF3131)

private val DarkIdeColors = darkColorScheme(
    primary = Color(0xFF4F9CFF),
    onPrimary = Color(0xFF001C3B),
    primaryContainer = Color(0xFF192967),
    onPrimaryContainer = Color(0xFFDCF1FF),
    secondary = Color(0xFF6DD58C),
    background = Color(0xFF0D1117),
    surface = Color(0xFF161B22),
    surfaceVariant = Color(0xFF21262D),
    onBackground = Color(0xFFE6EDF3),
    onSurface = Color(0xFFE6EDF3),
    onSurfaceVariant = Color(0xFF8B949E),
    outline = Color(0xFF30363D),
    error = Color(0xFFF85149)
)

@Composable
fun PocketGravityTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkIdeColors,
        content = content
    )
}
