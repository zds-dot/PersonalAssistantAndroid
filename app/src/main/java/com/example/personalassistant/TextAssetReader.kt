package com.example.personalassistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.personalassistant.data.Asset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlin.math.roundToInt

@Composable
internal fun TextAssetReaderDialog(asset: Asset, onClose: () -> Unit) {
    val context = LocalContext.current
    val pageColors = listOf(Color(0xFFF3F0E5), Color(0xFFE9E3CF), Color(0xFFDCE8DD), Color(0xFFE1E8F1), Color(0xFFEBDDC2))
    var colorIndex by remember { mutableIntStateOf(1) }
    var fontSize by remember { mutableFloatStateOf(19f) }
    var showSettings by remember { mutableStateOf(false) }
    var seekProgress by remember { mutableFloatStateOf(Float.NaN) }
    var pageIndex by rememberSaveable(asset.uri) { mutableIntStateOf(0) }
    var text by remember(asset.uri) { mutableStateOf<String?>(null) }
    var error by remember(asset.uri) { mutableStateOf<String?>(null) }
    var showContents by rememberSaveable(asset.uri) { mutableStateOf(false) }
    val paragraphs = remember(text) { text?.split(Regex("\\r?\\n+")).orEmpty().map(String::trim).filter(String::isNotEmpty) }
    val contents = remember(paragraphs) { buildTableOfContents(paragraphs) }
    val paragraphOffsets = remember(text, paragraphs) {
        val source = text.orEmpty()
        var cursor = 0
        paragraphs.map { paragraph ->
            val found = source.indexOf(paragraph, cursor).let { if (it < 0) source.indexOf(paragraph) else it }
            if (found >= 0) cursor = found + paragraph.length
            found.coerceAtLeast(0)
        }
    }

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
                        require(total <= 16 * 1024 * 1024) { "文件超过 16 MB，暂时无法安全载入阅读器" }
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
          BoxWithConstraints(Modifier.fillMaxSize()) {
            val usableWidth = (maxWidth.value - 52f).coerceAtLeast(120f)
            val contentHeight = (maxHeight.value - 250f - if (showSettings) 100f else 0f).coerceAtLeast(180f)
            val charsPerLine = (usableWidth / fontSize).toInt().coerceAtLeast(8)
            val linesPerPage = (contentHeight / (fontSize * 1.85f)).toInt().coerceAtLeast(5)
            val charsPerPage = (charsPerLine * linesPerPage * .78f).toInt().coerceAtLeast(120)
            val pages = remember(text, charsPerPage) { paginateText(text.orEmpty(), charsPerPage) }
            LaunchedEffect(pages.size) { pageIndex = pageIndex.coerceIn(0, pages.lastIndex.coerceAtLeast(0)) }
            val currentPage = pageIndex.coerceIn(0, pages.lastIndex.coerceAtLeast(0))
            val currentOffset = pages.getOrNull(currentPage)?.start ?: 0
            val currentHeading = contents.lastOrNull { entry -> paragraphOffsets.getOrNull(entry.index)?.let { it <= currentOffset } == true }?.title ?: "—"
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                    Text(asset.userLabel ?: asset.displayName, Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { showContents = true }) { Text("目录") }
                    TextButton(onClick = { showSettings = !showSettings }) {
                        Icon(Icons.Default.Settings, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("阅读设置")
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        text != null -> Text(
                            text = text!!.substring(pages[currentPage].start, pages[currentPage].end),
                            modifier = Modifier.fillMaxSize().padding(horizontal = 26.dp, vertical = 24.dp),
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
                if (text != null) {
                    val lastPage = pages.lastIndex.coerceAtLeast(0)
                    Column(Modifier.fillMaxWidth().padding(bottom = 30.dp)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Slider(
                                value = if (!seekProgress.isNaN()) seekProgress else if (lastPage == 0) 0f else currentPage.toFloat() / lastPage,
                                onValueChange = { target ->
                                    seekProgress = target
                                    pageIndex = (target * lastPage).roundToInt().coerceIn(0, lastPage)
                                },
                                onValueChangeFinished = { seekProgress = Float.NaN },
                                enabled = lastPage > 0,
                                modifier = Modifier.weight(1f),
                            )
                            val displayedPage = if (seekProgress.isNaN()) currentPage + 1 else (seekProgress * lastPage).roundToInt() + 1
                            Text("第 $displayedPage / ${pages.size} 页", style = MaterialTheme.typography.labelSmall, color = Color(0xFF716A5C))
                        }
                        Row(Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(enabled = currentPage > 0, onClick = { pageIndex = (currentPage - 1).coerceAtLeast(0) }) { Text("‹ 上一页") }
                            Text("${fontSize.toInt()} 号字", style = MaterialTheme.typography.labelMedium, color = Color(0xFF716A5C))
                            TextButton(enabled = currentPage < lastPage, onClick = { pageIndex = (currentPage + 1).coerceAtMost(lastPage) }) { Text("下一页 ›") }
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("TXT 阅读", style = MaterialTheme.typography.labelMedium, color = Color(0xFF716A5C))
                    }
                }
              }
              AnimatedVisibility(
                  visible = showContents,
                  modifier = Modifier.fillMaxSize(),
                  enter = slideInHorizontally { -it } + fadeIn(),
                  exit = slideOutHorizontally { -it } + fadeOut(),
              ) {
                  Row(Modifier.fillMaxSize()) {
                      Column(
                          Modifier.fillMaxHeight().fillMaxWidth(.82f)
                              .shadow(16.dp, RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp))
                              .background(Color(0xFFF0F1F4), RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp))
                              .safeDrawingPadding(),
                      ) {
                          Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                              Text(asset.userLabel ?: asset.displayName, Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.titleMedium)
                              TextButton(onClick = { showContents = false }) { Text("完成") }
                          }
                          HorizontalDivider(color = Color(0xFFDADCE1))
                          Text("当前阅读至：$currentHeading", Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 16.dp), color = Color(0xFF555A64), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                          if (contents.isEmpty()) {
                              Text("没有识别到目录索引或章节标题", Modifier.padding(horizontal = 22.dp, vertical = 12.dp), color = Color(0xFF777B84))
                          } else {
                              LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                                  itemsIndexed(contents) { _, entry ->
                                      val current = contents.lastOrNull { toc -> paragraphOffsets.getOrNull(toc.index)?.let { it <= currentOffset } == true }?.index == entry.index
                                      TextButton(
                                          onClick = {
                                              showContents = false
                                              val targetOffset = paragraphOffsets.getOrNull(entry.index) ?: 0
                                              pageIndex = pages.indexOfLast { it.start <= targetOffset }.coerceAtLeast(0)
                                          },
                                          modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                                          contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                      ) {
                                          Text(entry.title, Modifier.fillMaxWidth(), maxLines = 2, color = if (current) Color(0xFFD68B38) else Color(0xFF242832), style = MaterialTheme.typography.bodyMedium)
                                      }
                                  }
                              }
                          }
                      }
                      Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black.copy(alpha = .38f)).clickable { showContents = false })
                  }
              }
            }
          }
    }
}

private data class ReaderTocEntry(val index: Int, val title: String)
private data class ReaderPage(val start: Int, val end: Int)

private fun paginateText(text: String, pageChars: Int): List<ReaderPage> {
    if (text.isEmpty()) return listOf(ReaderPage(0, 0))
    val pages = mutableListOf<ReaderPage>()
    var start = 0
    while (start < text.length) {
        val limit = (start + pageChars).coerceAtMost(text.length)
        var end = limit
        if (limit < text.length) {
            val lineBreak = text.lastIndexOf('\n', limit - 1).takeIf { it >= start + pageChars * 0.55f }
            val wordBreak = if (lineBreak == null) text.lastIndexOf(' ', limit - 1).takeIf { it >= start + pageChars * 0.75f } else null
            end = (lineBreak ?: wordBreak)?.plus(1) ?: limit
        }
        if (end <= start) end = limit
        pages += ReaderPage(start, end)
        start = end
    }
    return pages
}

private fun buildTableOfContents(paragraphs: List<String>): List<ReaderTocEntry> {
    val chapter = Regex("^(第[零〇一二两三四五六七八九十百千万\\d]+[章节回卷篇部集].{0,80}|卷[之第]?[零〇一二两三四五六七八九十百千万\\d]+[：:].{0,80}|[一二三四五六七八九十]+[.、． ]+.{1,90}|序章|楔子|前言|后记|附录|Chapter\\s+[\\dIVXLC]+.*|Part\\s+[\\dIVXLC]+.*|\\d{1,4}[.、． ]+\\S.{0,80})$", RegexOption.IGNORE_CASE)
    val recognized = paragraphs.mapIndexedNotNull { index, line ->
        val title = line.trim().removePrefix("#").trim()
        if (title.length <= 80 && chapter.matches(title)) ReaderTocEntry(index, title) else null
    }
    val marker = paragraphs.indexOfFirst { it.length <= 60 && it.contains("目录") || it.length <= 60 && it.contains("目錄") }
    val indexed = mutableListOf<ReaderTocEntry>()
    if (marker >= 0) {
        val candidates = mutableListOf<String>()
        var blockEnd = marker + 1
        while (blockEnd < paragraphs.size && blockEnd <= marker + 50) {
            val line = paragraphs[blockEnd].trim()
            val startsBody = line.length > 180 && !line.startsWith("卷")
            val bodyVolumeHeading = line.startsWith("奇门") && line.contains("卷之") && !line.contains("：") && !line.contains(":")
            if (startsBody || bodyVolumeHeading) break
            val cleaned = Regex("^卷[之第]?[零〇一二两三四五六七八九十百千万\\d]+[：:]\\s*").replace(line, "")
            candidates += cleaned.split(Regex("[\\s　、,，;；|]+"))
            blockEnd++
        }
        val bodyIndices = (blockEnd until paragraphs.size).toList()
        candidates.asSequence().map { it.trim().trim(':', '：', '、', ',', '，', ';', '；', '·') }
            .filter { it.length in 2..60 }
            .distinct()
            .take(500)
            .forEach { title ->
                val target = bodyIndices.firstOrNull { index ->
                    val bodyLine = paragraphs[index]
                    bodyLine == title || bodyLine.startsWith(title) || bodyLine.contains(title)
                }
                if (target != null) indexed += ReaderTocEntry(target, title)
            }
    }
    return (indexed + recognized).distinctBy { it.index }.sortedBy { it.index }.take(500)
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
