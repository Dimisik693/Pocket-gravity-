package com.pocketgravity.ide.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val NeonGreen = Color(0xFF16A34A)
val NeonRed = Color(0xFFDC2626)
val HairlineBorder = Color(0xFFE5E7EB)
val MutedText = Color(0xFF6B7280)
val SubtleSurface = Color(0xFFF7F8FA)

private val LightMinimalColors = lightColorScheme(
    primary = Color(0xFF111827),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF3F4F6),
    onPrimaryContainer = Color(0xFF111827),
    secondary = Color(0xFF2563EB),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFFFFFFF),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF5F6F8),
    onBackground = Color(0xFF111827),
    onSurface = Color(0xFF111827),
    onSurfaceVariant = Color(0xFF6B7280),
    outline = Color(0xFFE5E7EB),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF)
)

@Composable
fun PocketGravityTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightMinimalColors,
        content = content
    )
}
