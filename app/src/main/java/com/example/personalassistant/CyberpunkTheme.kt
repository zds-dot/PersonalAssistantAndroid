package com.example.personalassistant

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.CardDefaults
import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.Modifier

private val CyberColors = darkColorScheme(
    primary = Color(0xFF36E7FF),
    onPrimary = Color(0xFF041117),
    secondary = Color(0xFFFF43D0),
    onSecondary = Color(0xFF190716),
    tertiary = Color(0xFF9B75FF),
    background = Color(0xE8070A13),
    onBackground = Color(0xFFEAF3FF),
    surface = Color(0xD90D1324),
    onSurface = Color(0xFFEAF3FF),
    surfaceVariant = Color(0xC7141D32),
    onSurfaceVariant = Color(0xFF9AABC7),
    outline = Color(0xFF287B91),
    error = Color(0xFFFF5C79),
)

@Composable
fun CyberpunkTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = CyberColors, shapes = androidx.compose.material3.Shapes(
            extraSmall = RoundedCornerShape(5.dp),
            small = RoundedCornerShape(8.dp),
            medium = RoundedCornerShape(12.dp),
            large = RoundedCornerShape(16.dp),
            extraLarge = RoundedCornerShape(20.dp),
        )) {
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF060913), Color(0xFF11152B), Color(0xFF090817))))) {
            Box(Modifier.align(Alignment.TopEnd).size(460.dp).background(
                Brush.radialGradient(listOf(Color(0x554A1A72), Color(0x22351959), Color.Transparent))))
            Box(Modifier.align(Alignment.BottomStart).size(440.dp).background(
                Brush.radialGradient(listOf(Color(0x44300868), Color(0x22200C46), Color.Transparent))))
            Box(Modifier.align(Alignment.CenterEnd).size(300.dp).background(
                Brush.radialGradient(listOf(Color(0x2230D8F0), Color.Transparent))))
            content()
        }
    }
}

@Composable
fun cyberGlassColors() = CardDefaults.cardColors(containerColor = Color(0xB80C1428))

fun cyberNeonBorder() = BorderStroke(1.dp, Brush.linearGradient(
    listOf(Color(0xFF36E7FF), Color(0x8836E7FF), Color(0x99A748FF), Color(0xFFFF43D0))))
