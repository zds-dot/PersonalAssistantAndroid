package com.example.personalassistant

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration

private const val TXT_TARGET = "txt-target"
private val inlineTarget = Regex(
    """(?i)(?<![a-z0-9_@])(?:(?:https?://|www\.)[a-z0-9][^\s<>"“”‘’，。；！？、【】（）]+|[a-z0-9_+%.-]+@(?:[a-z0-9-]+\.)+[a-z]{2,63}|(?:[a-z0-9-]+\.)+(?:com|cn|net|org|edu|gov|io|me|co|app|info|cc|xyz|ai)(?![a-z0-9_-])(?:[/?#][^\s<>"“”‘’，。；！？、【】（）]*)?|(?:\+?86[ -]?)?1[3-9]\d[ -]?\d{4}[ -]?\d{4}(?!\d))"""
)

internal fun AnnotatedString.Builder.markTxtTargets(body: String, dark: Boolean = false) {
    for (hit in inlineTarget.findAll(body)) {
        var token = hit.value.trimEnd('.', ',', ';', ':', '!', '?', '\'', ']', '}', '》', '」', '』')
        while (token.endsWith(')') && token.count { it == ')' } > token.count { it == '(' }) token = token.dropLast(1)
        val web = token.startsWith("https://", true) || token.startsWith("http://", true) || token.startsWith("www.", true)
        val email = !web && '@' in token
        val phone = !web && !email && '.' !in token && token.all { it.isDigit() || it in "+ -" }
        val url = when {
            email -> "mailto:$token"
            phone -> "tel:" + token.filter { it.isDigit() || it == '+' }
            token.startsWith("https://", true) || token.startsWith("http://", true) -> token
            else -> "https://$token"
        }
        val start = hit.range.first
        val end = start + token.length
        val ink = if (dark) Color.White else Color.Black
        val green = if (dark) markedGreen else Color(0xFF006427)
        val style = when {
            email -> SpanStyle(color = Color.Black, background = markedGreen, fontWeight = FontWeight.Medium)
            phone -> SpanStyle(color = ink, fontStyle = FontStyle.Italic)
            else -> SpanStyle(color = green, fontWeight = FontWeight.Bold)
        }
        addStyle(style.copy(textDecoration = TextDecoration.Underline), start, end)
        addStringAnnotation(TXT_TARGET, url, start, end)
    }
}

internal fun TextLayoutResult.openTxtTarget(context: Context, point: Offset): Boolean {
    val body = layoutInput.text
    if (body.isEmpty() || point.x < 0 || point.y < 0 || point.y >= size.height) return false
    val offset = getOffsetForPosition(point)
    val target = listOf(offset, offset - 1).firstNotNullOfOrNull { i ->
        if (i !in body.indices || !getBoundingBox(i).contains(point)) null
        else body.getStringAnnotations(TXT_TARGET, i, i + 1).firstOrNull()?.item
    } ?: return false
    val uri = Uri.parse(target).normalizeScheme()
    val action = when (uri.scheme) {
        "http", "https" -> Intent.ACTION_VIEW
        "mailto" -> Intent.ACTION_SENDTO
        "tel" -> Intent.ACTION_DIAL
        else -> return false
    }
    try { context.startActivity(Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (_: android.content.ActivityNotFoundException) { Toast.makeText(context, "没有可打开此内容的应用", Toast.LENGTH_SHORT).show() }
    catch (_: SecurityException) { Toast.makeText(context, "系统限制了此操作", Toast.LENGTH_SHORT).show() }
    return true
}
