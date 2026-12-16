package com.example.personalassistant

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.personalassistant.data.Asset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

@Composable
internal fun TextAssetReaderDialog(asset: Asset, onClose: () -> Unit) {
    val context = LocalContext.current
    val pageColors = listOf(Color(0xFFF3F0E5), Color(0xFFE9E3CF), Color(0xFFDCE8DD), Color(0xFFE1E8F1), Color(0xFFEBDDC2))
    var colorIndex by remember { mutableIntStateOf(1) }
    var fontSize by remember { mutableFloatStateOf(19f) }
    var showSettings by remember { mutableStateOf(false) }
    var text by remember(asset.uri) { mutableStateOf<String?>(null) }
    var error by remember(asset.uri) { mutableStateOf<String?>(null) }

    LaunchedEffect(asset.uri) {
        text = null
        error = null
        runCatching {
            withContext(Dispatchers.IO) {
                val output = ByteArrayOutputStream()
                context.contentResolver.openInputStream(android.net.Uri.parse(asset.uri))?.use { input ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 32 * 1024 * 1024) { "文件超过 32 MB，暂时无法在阅读器中打开" }
                        output.write(buffer, 0, count)
                    }
                } ?: throw java.io.IOException("无法读取这个 TXT 文件，请检查文件权限")
                decodeText(output.toByteArray())
            }
        }.onSuccess { text = it }
            .onFailure { error = it.message ?: "文件读取失败" }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = pageColors[colorIndex]) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                    Text(asset.userLabel ?: asset.displayName, Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { showSettings = !showSettings }) {
                        Icon(Icons.Default.Settings, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("阅读设置")
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        text != null -> Text(
                            text = text!!,
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 26.dp, vertical = 24.dp),
                            color = Color(0xFF302D27),
                            fontSize = fontSize.sp,
                            lineHeight = (fontSize * 1.85f).sp,
                            letterSpacing = 0.35.sp,
                        )
                        error != null -> Text(error!!, Modifier.align(Alignment.Center).padding(28.dp), color = Color(0xFF7B392F))
                        else -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color(0xFF82765D))
                    }
                }
                if (showSettings) {
                    Column(Modifier.fillMaxWidth().background(pageColors[colorIndex]).padding(horizontal = 20.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("A−", style = MaterialTheme.typography.labelLarge)
                            Slider(value = fontSize, onValueChange = { fontSize = it }, valueRange = 14f..30f, modifier = Modifier.weight(1f))
                            Text("A+", style = MaterialTheme.typography.labelLarge)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("背景", style = MaterialTheme.typography.labelMedium, color = Color(0xFF625D53))
                            pageColors.forEachIndexed { index, color ->
                                Box(
                                    Modifier.size(36.dp).background(color, CircleShape)
                                        .then(if (index == colorIndex) Modifier.padding(3.dp).background(color, CircleShape) else Modifier)
                                        .clickable { colorIndex = index },
                                )
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("TXT 阅读", style = MaterialTheme.typography.labelMedium, color = Color(0xFF716A5C))
                    Text("${fontSize.toInt()} 号字", style = MaterialTheme.typography.labelMedium, color = Color(0xFF716A5C))
                }
            }
        }
    }
}

private fun decodeText(bytes: ByteArray): String {
    val (charset, offset) = when {
        bytes.startsWith(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())) -> Charsets.UTF_8 to 3
        bytes.startsWith(byteArrayOf(0xFF.toByte(), 0xFE.toByte())) -> Charsets.UTF_16LE to 2
        bytes.startsWith(byteArrayOf(0xFE.toByte(), 0xFF.toByte())) -> Charsets.UTF_16BE to 2
        else -> null to 0
    }
    if (charset != null) return charset.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString().removePrefix("\uFEFF")
    val utf8 = runCatching {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()
    if (utf8 != null) return utf8.removePrefix("\uFEFF")
    val utf16 = if (bytes.size > 3 && bytes.take(32).count { it == 0.toByte() } > 4) Charsets.UTF_16LE else null
    return (utf16 ?: Charset.forName("GB18030")).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
}

private fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
