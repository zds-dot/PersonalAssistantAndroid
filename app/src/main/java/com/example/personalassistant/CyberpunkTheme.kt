package com.example.personalassistant

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

private val CyberColors = darkColorScheme(
    primary = Color(0xFF36E7FF),
    onPrimary = Color(0xFF041117),
    primaryContainer = Color(0xFF25475D),
    onPrimaryContainer = Color(0xFFE6FBFF),
    secondary = Color(0xFFFF43D0),
    onSecondary = Color(0xFF190716),
    secondaryContainer = Color(0xFF50375D),
    onSecondaryContainer = Color(0xFFFFE7FA),
    tertiary = Color(0xFFD1B8FF),
    onTertiary = Color(0xFF211536),
    tertiaryContainer = Color(0xFF453764),
    onTertiaryContainer = Color(0xFFF4EAFF),
    background = Color(0xFF202941),
    onBackground = Color(0xFFF7FAFF),
    surface = Color(0xFF2D3B58),
    onSurface = Color(0xFFF7FAFF),
    surfaceVariant = Color(0xFF3B4B6B),
    onSurfaceVariant = Color(0xFFD6E2F7),
    outline = Color(0xFF7AB9CF),
    error = Color(0xFFFF9CAD),
)

private val RedColors = lightColorScheme(
    primary = Color(0xFFFFC346),
    onPrimary = Color(0xFF252525),
    secondary = Color(0xFFDE9820),
    onSecondary = Color(0xFF252525),
    tertiary = Color(0xFFFFC346),
    background = Color(0xFFFFF8E9),
    onBackground = Color(0xFF24211B),
    surface = Color(0xFFFFFCF5),
    onSurface = Color(0xFF24211B),
    surfaceVariant = Color(0xFFF7EBD6),
    onSurfaceVariant = Color(0xFF5B5449),
    primaryContainer = Color(0xFFF4E1BF),
    onPrimaryContainer = Color(0xFF252525),
    secondaryContainer = Color(0xFFF8E9C8),
    onSecondaryContainer = Color(0xFF252525),
    outline = Color(0xFFE5A529),
    error = Color(0xFFB3261E),
)

internal const val UI_THEME_PREFERENCES = "assistant_visual_theme"
internal const val UI_THEME_RED_KEY = "red_theme_enabled"

internal fun isRedThemeEnabled(context: android.content.Context) =
    context.getSharedPreferences(UI_THEME_PREFERENCES, android.content.Context.MODE_PRIVATE)
        .getBoolean(UI_THEME_RED_KEY, false)

internal fun applyVisualSystemBars(window: android.view.Window, redTheme: Boolean) {
    window.statusBarColor = if (redTheme) android.graphics.Color.rgb(255, 219, 111) else android.graphics.Color.rgb(6, 9, 19)
    window.navigationBarColor = if (redTheme) android.graphics.Color.rgb(255, 247, 240) else android.graphics.Color.rgb(5, 8, 18)
    androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
        isAppearanceLightStatusBars = redTheme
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
    RoundedCornerShape(14.dp)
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
    val particleDrift = motion.animateFloat(0f, 1f, infiniteRepeatable(tween(22000, easing = LinearEasing), RepeatMode.Restart), label = "particle drift")
    MaterialTheme(colorScheme = CyberColors, shapes = androidx.compose.material3.Shapes(
            extraSmall = RoundedCornerShape(5.dp),
            small = RoundedCornerShape(8.dp),
            medium = RoundedCornerShape(12.dp),
            large = RoundedCornerShape(16.dp),
            extraLarge = RoundedCornerShape(20.dp),
        )) {
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF183247), Color(0xFF242841), Color(0xFF382744))))) {
            Box(Modifier.align(Alignment.TopEnd).size(460.dp).background(
                Brush.radialGradient(listOf(Color(0x554A1A72), Color(0x22351959), Color.Transparent))))
            Box(Modifier.align(Alignment.BottomStart).size(440.dp).background(
                Brush.radialGradient(listOf(Color(0x44300868), Color(0x22200C46), Color.Transparent))))
            Box(Modifier.align(Alignment.CenterEnd).size(300.dp).background(
                Brush.radialGradient(listOf(Color(0x2230D8F0), Color.Transparent))))
            Canvas(Modifier.fillMaxSize()) {
                val drift = particleDrift.value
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
                    val x = w * (if (i % 2 == 0) .03f + seed * .12f else .97f - seed * .12f)
                    val y = h * ((seed + drift * (.22f + (i % 4) * .06f) + i * .091f) % 1f)
                    val radius = if (i % 7 == 0) 2.2f else 1.1f
                    val tint = if (i % 3 == 0) Color(0xFF36E7FF) else Color(0xFFFF43D0)
                    drawCircle(tint.copy(alpha = if (i % 4 == 0) .48f else .24f), radius, Offset(x, y))
                }
            }
            CompositionLocalProvider(LocalContentColor provides CyberColors.onBackground, content = content)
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
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFFFFF8F1), Color(0xFFFFF2CE), Color(0xFFFFFBF7))))) {
            // Red theme is a warm editorial/lacquer identity: broad red masthead,
            // silk-like gold curves and paper surfaces, with no neon grid or particles.
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(174.dp).background(
                Brush.verticalGradient(listOf(Color(0xFFFFC453), Color(0xFFFFC21A), Color(0xFFFFF0A3)))))
            Box(Modifier.align(Alignment.BottomStart).size(460.dp).background(
                Brush.radialGradient(listOf(Color(0x35FFB000), Color(0x18FFD24A), Color.Transparent))))
            Box(Modifier.align(Alignment.TopEnd).size(300.dp).background(
                Brush.radialGradient(listOf(Color(0x44FFE04A), Color(0x00FF9B00)))))
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val gold = Color(0xFFFFD26F)
                val paleGold = Color(0xFFFFE8B0)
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
    containerColor = if (isWarmVisualTheme()) Color(0xF7FFFCF8) else Color(0xE3334563),
    contentColor = MaterialTheme.colorScheme.onSurface,
)

@Composable
internal fun Modifier.cyberPanelDetail(): Modifier {
    if (isWarmVisualTheme()) return this
    return drawWithCache {
        val glow = Brush.horizontalGradient(
            0f to Color(0x2436E7FF),
            .32f to Color.Transparent,
            .72f to Color.Transparent,
            1f to Color(0x22FF43D0),
        )
        val edge = Brush.horizontalGradient(
            0f to Color(0xDD72F3FF),
            .24f to Color.Transparent,
            .76f to Color.Transparent,
            1f to Color(0xDDFF85E1),
        )
        onDrawBehind {
            drawRect(glow)
            val inset = 11.dp.toPx()
            if (size.width > inset * 2) {
                drawLine(edge, Offset(inset, 2.dp.toPx()),
                    Offset(size.width - inset, 2.dp.toPx()), strokeWidth = 1.dp.toPx())
                val end = Offset(size.width - inset, size.height - 8.dp.toPx())
                repeat(3) { index ->
                    val x = end.x - index * 5.dp.toPx()
                    drawLine(Color(0x99FF85E1), Offset(x - 3.dp.toPx(), end.y),
                        Offset(x, end.y - 3.dp.toPx()), strokeWidth = 1.dp.toPx())
                }
            }
        }
    }
}

@Composable
fun cyberGlassElevation() = CardDefaults.cardElevation(
    defaultElevation = if (isWarmVisualTheme()) 2.dp else 5.dp,
    pressedElevation = 1.dp,
)

@Composable
fun cyberNeonBorder() = BorderStroke(1.dp, Brush.linearGradient(
    if (isWarmVisualTheme()) listOf(Color(0x80FFBA39), Color(0x40FFCC65), Color(0x80FFCE61))
    else listOf(Color(0xAA73E9FA), Color(0x52688BC2), Color(0x997EB9E9), Color(0xAAF384D9)),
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
            val colors = if (warmTheme) listOf(Color(0xFFFFB528), Color(0xFFFFA500), Color(0xFFFFD52E))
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
            .background(if (redTheme) Color(0xFFFFA20A) else Color(0xFF10182B))
            .semantics { contentDescription = "界面主题切换，左侧黑色赛博朋克，右侧白色暖橙黄主题" }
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
        val trackColor = if (redTheme) Color(0xFF252525) else Color(0xFF10182B)
        androidx.compose.material3.Surface(
            Modifier.offset(x = knobX).size(34.dp),
            shape = CircleShape,
            color = if (redTheme) Color(0xFFFFE1A0) else Color(0xFF36E7FF),
            shadowElevation = 5.dp,
        ) { }
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).fillMaxSize().clickable { onThemeChange(false) }, contentAlignment = Alignment.Center) {
                androidx.compose.material3.Text("黑", color = if (!redTheme) Color(0xFF07131A) else Color(0xFF252525), fontWeight = FontWeight.Bold)
            }
            Box(Modifier.weight(1f).fillMaxSize().clickable { onThemeChange(true) }, contentAlignment = Alignment.Center) {
                androidx.compose.material3.Text("白", color = if (redTheme) trackColor else Color(0xFFFFE9DD), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun LibraryAction(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    val warm = isWarmVisualTheme()
    val scheme = MaterialTheme.colorScheme
    androidx.compose.material3.OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = visualPanelShape(7.dp),
        border = BorderStroke(1.dp, scheme.outline.copy(alpha = if (enabled) .65f else .26f)),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
            containerColor = if (warm) scheme.secondaryContainer else scheme.surface,
            contentColor = if (warm) scheme.onSecondaryContainer else scheme.onSurface,
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) { androidx.compose.material3.Text(label, style = MaterialTheme.typography.labelMedium) }
}

@Composable
internal fun LibraryCategoryRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String) {
    val warm = isWarmVisualTheme()
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().cyberPanelDetail().padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Surface(
            shape = visualPanelShape(6.dp),
            color = if (warm) scheme.secondaryContainer else Color(0xFF244862),
            contentColor = if (warm) scheme.onSecondaryContainer else Color(0xFF9DF1FF),
        ) {
            androidx.compose.material3.Icon(icon, null, Modifier.padding(8.dp).size(20.dp))
        }
        androidx.compose.material3.Text(
            title, Modifier.weight(1f).padding(horizontal = 12.dp),
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
        )
        androidx.compose.material3.Text("›", color = scheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
    }
}