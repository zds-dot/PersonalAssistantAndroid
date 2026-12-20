package com.example.personalassistant

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape

private val CyberColors = darkColorScheme(
    primary = Color(0xFF36E7FF),
    onPrimary = Color(0xFF041117),
    secondary = Color(0xFFFF43D0),
    onSecondary = Color(0xFF190716),
    tertiary = Color(0xFF9B75FF),
    background = Color(0xFF070A13),
    onBackground = Color(0xFFEAF3FF),
    surface = Color(0xFF0D1324),
    onSurface = Color(0xFFEAF3FF),
    surfaceVariant = Color(0xFF141D32),
    onSurfaceVariant = Color(0xFF9AABC7),
    outline = Color(0xFF287B91),
    error = Color(0xFFFF5C79),
)

@Composable
fun CyberpunkTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CyberColors,
        shapes = androidx.compose.material3.Shapes(
            extraSmall = RoundedCornerShape(5.dp),
            small = RoundedCornerShape(8.dp),
            medium = RoundedCornerShape(12.dp),
            large = RoundedCornerShape(16.dp),
            extraLarge = RoundedCornerShape(20.dp),
        ),
        content = content,
    )
}
