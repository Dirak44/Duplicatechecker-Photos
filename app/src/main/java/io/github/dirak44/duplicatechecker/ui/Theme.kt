package io.github.dirak44.duplicatechecker.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF2B3A67),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE2F5),
    onPrimaryContainer = Color(0xFF16214A),
    background = Color(0xFFF6F7FA),
    onBackground = Color(0xFF1A1D26),
    surface = Color(0xFFF6F7FA),
    onSurface = Color(0xFF1A1D26),
    onSurfaceVariant = Color(0xFF555B6B),
    surfaceContainerHighest = Color.White,
    outline = Color(0xFF7D8394),
    error = Color(0xFFB3352B),
    onError = Color.White,
)

private val Dark = darkColorScheme(
    primary = Color(0xFFB4C2F0),
    onPrimary = Color(0xFF16214A),
    primaryContainer = Color(0xFF35457A),
    onPrimaryContainer = Color(0xFFDCE2F5),
    background = Color(0xFF12141B),
    onBackground = Color(0xFFE4E6ED),
    surface = Color(0xFF12141B),
    onSurface = Color(0xFFE4E6ED),
    onSurfaceVariant = Color(0xFFAAB0C0),
    surfaceContainerHighest = Color(0xFF1F222C),
    outline = Color(0xFF7D8394),
    error = Color(0xFFF2A79B),
    onError = Color(0xFF5A150E),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
