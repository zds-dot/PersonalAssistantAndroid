package com.example.personalassistant

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.CardDefaults
import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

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

private val RedColors = lightColorScheme(
    primary = Color(0xFF9C171D),
    onPrimary = Color.White,
    secondary = Color(0xFFB88033),
    onSecondary = Color.White,
    tertiary = Color(0xFF6D322C),
    background = Color(0xFFFFF8F1),
    onBackground = Color(0xFF321B1A),
    surface = Color(0xFFFFFCF8),
    onSurface = Color(0xFF2D201D),
    surfaceVariant = Color(0xFFF7E8DF),
    onSurfaceVariant = Color(0xFF6A4540),
    primaryContainer = Color(0xFFF5D6D0),
    onPrimaryContainer = Color(0xFF4E1015),
    secondaryContainer = Color(0xFFF2E1C7),
    onSecondaryContainer = Color(0xFF4B2C18),
    outline = Color(0xFFC98B7D),
    error = Color(0xFFB3261E),
)

internal const val UI_THEME_PREFERENCES = "assistant_visual_theme"
internal const val UI_THEME_RED_KEY = "red_theme_enabled"

internal fun isRedThemeEnabled(context: android.content.Context) =
    context.getSharedPreferences(UI_THEME_PREFERENCES, android.content.Context.MODE_PRIVATE)
        .getBoolean(UI_THEME_RED_KEY, false)

internal fun applyVisualSystemBars(window: android.view.Window, redTheme: Boolean) {
    window.statusBarColor = if (redTheme) android.graphics.Color.rgb(126, 20, 24) else android.graphics.Color.rgb(6, 9, 19)
    window.navigationBarColor = if (redTheme) android.graphics.Color.rgb(255, 247, 240) else android.graphics.Color.rgb(5, 8, 18)
    androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
        isAppearanceLightStatusBars = false
        isAppearanceLightNavigationBars = redTheme
    }
}

@Composable
fun AppVisualTheme(redTheme: Boolean, content: @Composable () -> Unit) {
    if (redTheme) RedTheme(content) else CyberpunkTheme(content)
}

@Composable
fun isWarmVisualTheme() = MaterialTheme.colorScheme.background.luminance() > .5f

@Composable
fun visualPanelShape(cut: Dp = 12.dp) = if (isWarmVisualTheme()) {
    RoundedCornerShape(20.dp)
} else {
    androidx.compose.foundation.shape.CutCornerShape(cut)
}

@Composable
fun visualBubbleShape(cut: Dp = 12.dp) = if (isWarmVisualTheme()) {
    RoundedCornerShape(18.dp)
} else {
    androidx.compose.foundation.shape.CutCornerShape(cut)
}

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
private fun RedTheme(content: @Composable () -> Unit) {
    val motion = rememberInfiniteTransition(label = "red silk light")
    val drift = motion.animateFloat(0f, 1f, infiniteRepeatable(tween(18000, easing = LinearEasing), RepeatMode.Restart), label = "gold drift").value
    MaterialTheme(colorScheme = RedColors, shapes = androidx.compose.material3.Shapes(
        extraSmall = RoundedCornerShape(6.dp),
        small = RoundedCornerShape(10.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(22.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )) {
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFFFFF8F1), Color(0xFFF5E7DB), Color(0xFFFFFBF7))))) {
            // Red theme is a warm editorial/lacquer identity: broad red masthead,
            // silk-like gold curves and paper surfaces, with no neon grid or particles.
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(174.dp).background(
                Brush.verticalGradient(listOf(Color(0xFF760F18), Color(0xFFB31E24), Color(0xFF8F171E)))))
            Box(Modifier.align(Alignment.TopStart).fillMaxWidth(.19f).height(900.dp).background(
                Brush.horizontalGradient(listOf(Color(0xFF85131B), Color(0xFFC52D2B), Color(0x009C1B22)))))
            Box(Modifier.align(Alignment.BottomStart).size(460.dp).background(
                Brush.radialGradient(listOf(Color(0x20B52127), Color(0x12D5A460), Color.Transparent))))
            Box(Modifier.align(Alignment.TopEnd).size(300.dp).background(
                Brush.radialGradient(listOf(Color(0x2BE44738), Color(0x00C9272A)))))
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val gold = Color(0xFFFFD27D)
                val paleGold = Color(0xFFFFE6B5)
                val waveY = h * (.085f + .004f * kotlin.math.sin(drift * 6.283f))
                val ribbon = androidx.compose.ui.graphics.Path().apply {
                    moveTo(-w * .06f, waveY + h * .025f)
                    cubicTo(w * .18f, waveY + h * .070f, w * .38f, waveY + h * .022f, w * .58f, waveY - h * .012f)
                    cubicTo(w * .76f, waveY - h * .045f, w * .88f, waveY - h * .030f, w * 1.08f, waveY - h * .010f)
                }
                drawPath(ribbon, Brush.horizontalGradient(listOf(Color.Transparent, gold.copy(alpha = .42f), paleGold, gold, Color.Transparent)),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.6f))
                drawPath(ribbon, Brush.horizontalGradient(listOf(Color.Transparent, gold.copy(alpha = .20f), Color.Transparent)),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 15f))
                val lowerRibbon = androidx.compose.ui.graphics.Path().apply {
                    moveTo(-w * .06f, waveY + h * .038f)
                    cubicTo(w * .23f, waveY + h * .072f, w * .48f, waveY + h * .025f, w * 1.04f, waveY - h * .006f)
                }
                drawPath(lowerRibbon, gold.copy(alpha = .36f), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.1f))
                // Quiet paper grain and a restrained seal motif replace the cyber grid.
                for (i in 0 until 42) {
                    val x = w * ((i * 53 % 101) / 101f)
                    val y = h * ((i * 31 % 97) / 97f)
                    drawLine(Color(0x0E76202A), Offset(x, y), Offset(x + w * .018f, y), strokeWidth = .7f)
                }
                val sealCenter = Offset(w * .92f, h * .12f)
                drawCircle(Color(0x22FFE5B5), radius = w * .052f, center = sealCenter, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5f))
                drawCircle(Color(0x17FFE5B5), radius = w * .039f, center = sealCenter, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f))
            }
            content()
        }
    }
}

@Composable
fun cyberGlassColors() = CardDefaults.cardColors(
    containerColor = if (isWarmVisualTheme()) Color(0xF7FFFCF8) else Color(0x86101A31),
)

@Composable
fun cyberGlassElevation() = CardDefaults.cardElevation(defaultElevation = 7.dp, pressedElevation = 12.dp)

@Composable
fun cyberNeonBorder() = BorderStroke(1.dp, Brush.linearGradient(
    if (isWarmVisualTheme()) listOf(Color(0xFFC42028), Color(0xFFE8A15F), Color(0xFFFFD482), Color(0xFF9B171F))
    else listOf(Color(0xFF36E7FF), Color(0x8836E7FF), Color(0x99A748FF), Color(0xFFFF43D0)),
))

@Composable
fun CyberProgressIndicator(progress: Float?, modifier: Modifier = Modifier) {
    val warmTheme = isWarmVisualTheme()
    val motion = rememberInfiniteTransition(label = "progress glow")
    val phase = motion.animateFloat(0f, 1f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "progress sweep").value
    Canvas(modifier.height(7.dp)) {
        val r = size.height / 2
        drawRoundRect(if (warmTheme) Color(0xFFDCC8BC) else Color(0x66405270), cornerRadius = CornerRadius(r))
        val fraction = progress?.coerceIn(0f, 1f) ?: .28f
        val width = size.width * fraction
        if (width > 0f) {
            val colors = if (warmTheme) listOf(Color(0xFF9F2020), Color(0xFFE6784A), Color(0xFFF0C577))
                else listOf(Color(0xFF36E7FF), Color(0xFF6E78FF), Color(0xFFFF43D0))
            drawRoundRect(Brush.horizontalGradient(colors, endX = width),
                size = androidx.compose.ui.geometry.Size(width, size.height), cornerRadius = CornerRadius(r))
            val shineX = if (progress == null) size.width * phase else width * phase
            drawRoundRect(Brush.horizontalGradient(listOf(Color.Transparent, Color(0x88FFFFFF), Color.Transparent),
                startX = shineX - 40f, endX = shineX + 40f),
                size = androidx.compose.ui.geometry.Size(width, size.height), cornerRadius = CornerRadius(r))
        }
    }
}

@Composable
fun ThemeStyleSwitch(redTheme: Boolean, onThemeChange: (Boolean) -> Unit) {
    val knobX by animateDpAsState(if (redTheme) 39.dp else 3.dp, label = "theme knob")
    var dragDistance by remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(
        Modifier.width(76.dp).height(38.dp).clip(CircleShape)
            .background(if (redTheme) Color(0xFF8E211F) else Color(0xFF10182B))
            .semantics { contentDescription = "界面主题切换，左侧赛博朋克，右侧红色风格" }
            .pointerInput(redTheme) {
                detectHorizontalDragGestures(
                    onDragStart = { dragDistance = 0f },
                    onHorizontalDrag = { _, amount -> dragDistance += amount },
                    onDragEnd = { if (kotlin.math.abs(dragDistance) > 8f) onThemeChange(dragDistance > 0f) },
                    onDragCancel = { dragDistance = 0f },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val trackColor = if (redTheme) Color(0xFF8E211F) else Color(0xFF10182B)
        androidx.compose.material3.Surface(
            Modifier.offset(x = knobX).size(34.dp),
            shape = CircleShape,
            color = if (redTheme) Color(0xFFFFD58C) else Color(0xFF36E7FF),
            shadowElevation = 5.dp,
        ) { }
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).fillMaxSize().clickable { onThemeChange(false) }, contentAlignment = Alignment.Center) {
                androidx.compose.material3.Text("赛", color = if (!redTheme) Color(0xFF07131A) else Color(0xFFFFE9DD), fontWeight = FontWeight.Bold)
            }
            Box(Modifier.weight(1f).fillMaxSize().clickable { onThemeChange(true) }, contentAlignment = Alignment.Center) {
                androidx.compose.material3.Text("红", color = if (redTheme) trackColor else Color(0xFFFFE9DD), fontWeight = FontWeight.Bold)
            }
        }
    }
}
