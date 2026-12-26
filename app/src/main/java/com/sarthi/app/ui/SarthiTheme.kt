package com.sarthi.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Subtle monochrome theme: pure black background, crisp white outlines & text,
 * reserving green and red strictly for status indicators.
 */
object NexTeraColors {
    val IndicatorGreen = Color(0xFF22C55E)
    val IndicatorRed = Color(0xFFEF4444)
    val BorderSubtle = Color(0x2EFFFFFF)
    val BorderStrong = Color(0x55FFFFFF)
    val SurfaceCard = Color(0xCC0A0A0A)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFA1A1AA)
    val TextMuted = Color(0xFF71717A)
}

private val MonochromeDarkColors = darkColorScheme(
    primary = Color(0xFFFFFFFF),
    onPrimary = Color(0xFF000000),
    primaryContainer = Color(0xFF1A1A1A),
    onPrimaryContainer = Color(0xFFFFFFFF),
    secondary = Color(0xFFD4D4D8),
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFF141414),
    onSecondaryContainer = Color(0xFFE4E4E7),
    tertiary = NexTeraColors.IndicatorGreen,
    onTertiary = Color(0xFF000000),
    tertiaryContainer = Color(0xFF0E1A12),
    onTertiaryContainer = Color(0xFFE4E4E7),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF0A0A0A),
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF121212),
    onSurfaceVariant = Color(0xFFA1A1AA),
    error = NexTeraColors.IndicatorRed,
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF1C0C0C),
    onErrorContainer = Color(0xFFFCA5A5),
    outline = Color(0xFF3A3A3A),
)

@Composable
fun SarthiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MonochromeDarkColors,
        content = content,
    )
}
