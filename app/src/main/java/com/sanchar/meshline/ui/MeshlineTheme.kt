package com.sanchar.meshline.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val MeshlineColors = darkColorScheme(
    primary = Color(0xFF7ADCF2),
    onPrimary = Color(0xFF06212A),
    secondary = Color(0xFF9AAEC5),
    onSecondary = Color(0xFF142131),
    background = Color(0xFF0B1019),
    onBackground = Color(0xFFEAF2FA),
    surface = Color(0xFF121B28),
    onSurface = Color(0xFFEAF2FA),
    surfaceVariant = Color(0xFF1A2635),
    onSurfaceVariant = Color(0xFFA8B7C8),
    outline = Color(0xFF34465B),
    error = Color(0xFFFF8D94)
)

@Composable
fun MeshlineTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MeshlineColors,
        typography = androidx.compose.material3.Typography(),
        content = content
    )
}
