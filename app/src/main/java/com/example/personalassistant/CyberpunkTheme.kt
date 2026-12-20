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
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.Modifier
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween

private val CyberColors = darkColorScheme(
    primary = Color(0xFF36E7FF),
    onPrimary = Color(0xFF041117),
    secondary = Color(0xFFFF43D0),
    onSecondary = Color(0xFF190716),
    tertiary = Color(0xFF9B75FF),
    background = Color(0x70070A13),
    onBackground = Color(0xFFEAF3FF),
    surface = Color(0xA60D1324),
    onSurface = Color(0xFFEAF3FF),
    surfaceVariant = Color(0x98141D32),
    onSurfaceVariant = Color(0xFF9AABC7),
    outline = Color(0xFF287B91),
    error = Color(0xFFFF5C79),
)

@Composable
fun CyberpunkTheme(content: @Composable () -> Unit) {
    val motion = rememberInfiniteTransition(label = "cyber particles")
    val drift = motion.animateFloat(0f, 1f, infiniteRepeatable(tween(16000, easing = LinearEasing), RepeatMode.Restart), label = "particle drift").value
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
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val cyan = Color(0x5536E7FF)
                val pink = Color(0x66FF43D0)
                drawCircle(
                    Brush.radialGradient(listOf(Color(0x1836E7FF), Color(0x089B75FF), Color.Transparent)),
                    radius = w * .38f,
                    center = Offset(w * (.12f + .025f * kotlin.math.sin(drift * 6.283f)), h * .34f),
                )
                drawCircle(
                    Brush.radialGradient(listOf(Color(0x20FF43D0), Color(0x0A9B75FF), Color.Transparent)),
                    radius = w * .34f,
                    center = Offset(w * (.86f - .03f * kotlin.math.sin(drift * 6.283f)), h * .68f),
                )
                // Fine perspective grid across the lower edge.
                for (i in 0..12) {
                    val y = h * (.79f + i * .017f)
                    drawLine(Brush.horizontalGradient(listOf(Color.Transparent, cyan, pink, Color.Transparent)),
                        Offset(0f, y), Offset(w, y), strokeWidth = if (i % 3 == 0) 1.5f else .7f)
                }
                for (i in 0..14) {
                    val x = w * i / 14f
                    drawLine(cyan.copy(alpha = .28f), Offset(w * .5f, h * .78f), Offset(x, h), strokeWidth = .8f)
                }
                // Angular light rails frame the content without covering controls.
                drawLine(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC36E7FF), Color(0x88FF43D0), Color.Transparent)),
                    Offset(w * .018f, h * .12f), Offset(w * .018f, h * .86f), strokeWidth = 2.2f)
                drawLine(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAAFF43D0), Color(0x6636E7FF), Color.Transparent)),
                    Offset(w * .982f, h * .14f), Offset(w * .982f, h * .82f), strokeWidth = 2f)
                drawLine(Brush.horizontalGradient(listOf(Color(0x9936E7FF), Color(0xAA9B45FF), Color(0xCCFF43D0))),
                    Offset(w * .04f, h * .095f), Offset(w * .96f, h * .095f), strokeWidth = 1.4f)
                val beamX = w * (.08f + .84f * drift)
                drawLine(Brush.verticalGradient(listOf(Color.Transparent, Color(0x2236E7FF), Color(0x22FF43D0), Color.Transparent)),
                    Offset(beamX, h * .13f), Offset(beamX, h * .88f), strokeWidth = w * .055f)
                for (i in 0 until 9) {
                    val x = w * (.08f + (i * 37 % 83) / 100f)
                    val y = h * (.18f + (i * 29 % 67) / 100f)
                    val alpha = .18f + .12f * kotlin.math.abs(kotlin.math.sin(drift * 6.283f + i))
                    val glint = if (i % 2 == 0) Color(0xFF36E7FF) else Color(0xFFFF43D0)
                    drawLine(glint.copy(alpha = alpha), Offset(x - 3f, y), Offset(x + 3f, y), strokeWidth = 1.1f)
                    drawLine(glint.copy(alpha = alpha * .8f), Offset(x, y - 3f), Offset(x, y + 3f), strokeWidth = 1.1f)
                }
                // Sparse drifting light particles add depth while leaving reading areas clear.
                for (i in 0 until 34) {
                    val seed = (i * 73 % 101) / 101f
                    val x = w * ((seed + i * .137f) % 1f)
                    val y = h * ((seed + drift * (.22f + (i % 4) * .06f) + i * .091f) % 1f)
                    val radius = if (i % 7 == 0) 2.2f else 1.1f
                    val tint = if (i % 3 == 0) Color(0xFF36E7FF) else Color(0xFFFF43D0)
                    drawCircle(tint.copy(alpha = if (i % 4 == 0) .48f else .24f), radius, Offset(x, y))
                }
            }
            content()
        }
    }
}

@Composable
fun cyberGlassColors() = CardDefaults.cardColors(containerColor = Color(0x86101A31))

@Composable
fun cyberGlassElevation() = CardDefaults.cardElevation(defaultElevation = 7.dp, pressedElevation = 12.dp)

fun cyberNeonBorder() = BorderStroke(1.dp, Brush.linearGradient(
    listOf(Color(0xFF36E7FF), Color(0x8836E7FF), Color(0x99A748FF), Color(0xFFFF43D0))))

@Composable
fun CyberProgressIndicator(progress: Float?, modifier: Modifier = Modifier) {
    val motion = rememberInfiniteTransition(label = "progress glow")
    val phase = motion.animateFloat(0f, 1f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "progress sweep").value
    Canvas(modifier.height(7.dp)) {
        val r = size.height / 2
        drawRoundRect(Color(0x66405270), cornerRadius = CornerRadius(r))
        val fraction = progress?.coerceIn(0f, 1f) ?: .28f
        val width = size.width * fraction
        if (width > 0f) {
            drawRoundRect(Brush.horizontalGradient(listOf(Color(0xFF36E7FF), Color(0xFF6E78FF), Color(0xFFFF43D0)), endX = width),
                size = androidx.compose.ui.geometry.Size(width, size.height), cornerRadius = CornerRadius(r))
            val shineX = if (progress == null) size.width * phase else width * phase
            drawRoundRect(Brush.horizontalGradient(listOf(Color.Transparent, Color(0x88FFFFFF), Color.Transparent),
                startX = shineX - 40f, endX = shineX + 40f),
                size = androidx.compose.ui.geometry.Size(width, size.height), cornerRadius = CornerRadius(r))
        }
    }
}
