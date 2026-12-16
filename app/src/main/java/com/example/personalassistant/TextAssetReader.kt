package com.example.personalassistant

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.personalassistant.data.Asset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlin.math.roundToInt

private val readerBackgrounds = listOf(
    Color(0xFFF3F0E5), Color(0xFFE9E3CF), Color(0xFFDCE8DD), Color(0xFFE1E8F1), Color(0xFFEBDDC2),
)
private val readerInk = Color(0xFF302D27)
private val readerMuted = Color(0xFF716A5C)
private val readerHighlight = Color(0xFFF5D58D)

@Composable
internal fun TextAssetReaderDialog(asset: Asset, onClose: () -> Unit) {
    val context = LocalContext.current
    val title = asset.userLabel ?: asset.displayName
    var colorIndex by rememberSaveable { mutableIntStateOf(1) }
    var fontSize by rememberSaveable { mutableFloatStateOf(19f) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showContents by rememberSaveable(asset.uri) { mutableStateOf(false) }
    var showSearch by rememberSaveable(asset.uri) { mutableStateOf(false) }
    var query by rememberSaveable(asset.uri) { mutableStateOf("") }
    var document by remember(asset.uri) { mutableStateOf<ReaderDocument?>(null) }
    var error by remember(asset.uri) { mutableStateOf<String?>(null) }
    var seekProgress by remember(asset.uri) { mutableStateOf<Float?>(null) }
    var selectedMatch by remember(asset.uri) { mutableStateOf<ReaderMatch?>(null) }
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    val blockLayouts = remember(asset.uri) { mutableStateMapOf<Int, TextLayoutResult>() }
    var seekJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(asset.uri) {
        try {
            document = withContext(Dispatchers.IO) {
                val bytes = context.contentResolver.openInputStream(Uri.parse(asset.uri))?.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(output.size() + count <= 16 * 1024 * 1024) { "文件超过 16 MB，暂时无法安全载入阅读器" }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                } ?: throw IOException("无法读取这个 TXT 文件，请检查文件权限")
                makeReaderDocument(decodeText(bytes))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "文件读取失败"
        }
    }

    fun jumpTo(offset: Int, toEnd: Boolean = false, preview: Boolean = false) {
        val book = document ?: return
        if (book.text.isEmpty()) return
        val target = offset.coerceIn(0, book.text.lastIndex)
        val index = book.blockIndexAt(target)
        seekJob?.cancel()
        seekJob = scope.launch {
            scroll.scrollToItem(index)
            if (preview) return@launch
            val layout = withTimeoutOrNull(750L) {
                snapshotFlow { blockLayouts[index] }.filterNotNull().first()
            }
            if (layout != null && layout.layoutInput.text.isNotEmpty()) {
                val localOffset = (target - book.starts[index]).coerceAtMost(layout.layoutInput.text.lastIndex)
                val line = layout.getLineForOffset(localOffset)
                val top = if (toEnd) layout.size.height else layout.getLineTop(line).roundToInt()
                if (top > 0) scroll.scrollToItem(index, top)
            }
            seekProgress = null
        }
    }

    val readingOffset by remember(document) {
        derivedStateOf {
            val book = document ?: return@derivedStateOf 0
            if (scroll.canScrollBackward && !scroll.canScrollForward) return@derivedStateOf book.text.length
            val index = scroll.firstVisibleItemIndex
            val start = book.starts.getOrNull(index) ?: return@derivedStateOf 0
            val layout = blockLayouts[index] ?: return@derivedStateOf start
            val line = layout.getLineForVerticalPosition(scroll.firstVisibleItemScrollOffset.toFloat())
            start + layout.getLineStart(line)
        }
    }

    fun back() {
        when {
            showContents -> showContents = false
            showSearch -> showSearch = false
            showSettings -> showSettings = false
            else -> onClose()
        }
    }

    Dialog(
        onDismissRequest = ::back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = readerBackgrounds[colorIndex]) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Row(
                        Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                        Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(enabled = document != null, onClick = { showContents = true }) { Text("目录") }
                        IconButton(enabled = document != null, onClick = { showSearch = true }) {
                            Icon(Icons.Default.Search, "搜索正文")
                        }
                        IconButton(onClick = { showSettings = !showSettings }) {
                            Icon(Icons.Default.Settings, "阅读设置")
                        }
                    }
                    val book = document
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when {
                            error != null -> Text(error.orEmpty(), Modifier.align(Alignment.Center).padding(28.dp), color = Color(0xFF7B392F))
                            book == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = readerMuted)
                            book.text.isEmpty() -> Text("这个文件没有正文", Modifier.align(Alignment.Center), color = readerMuted)
                            else -> LazyColumn(
                                state = scroll,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 26.dp, vertical = 12.dp),
                            ) {
                                items(count = book.starts.size) { index ->
                                    val start = book.starts[index]
                                    val end = book.starts.getOrNull(index + 1) ?: book.text.length
                                    val displayEnd = if (index < book.starts.lastIndex && book.text[end - 1] == '\n') end - 1 else end
                                    val body = remember(book, index, selectedMatch) {
                                        buildAnnotatedString {
                                            append(book.text.substring(start, displayEnd))
                                            selectedMatch?.let { match ->
                                                val from = maxOf(start, match.start)
                                                val to = minOf(displayEnd, match.end)
                                                if (from < to) addStyle(SpanStyle(background = readerHighlight), from - start, to - start)
                                            }
                                        }
                                    }
                                    DisposableEffect(index) {
                                        onDispose { blockLayouts.remove(index) }
                                    }
                                    Text(
                                        text = body,
                                        modifier = Modifier.fillMaxWidth(),
                                        color = readerInk,
                                        fontSize = fontSize.sp,
                                        lineHeight = (fontSize * 1.85f).sp,
                                        letterSpacing = 0.35.sp,
                                        onTextLayout = { blockLayouts[index] = it },
                                    )
                                }
                            }
                        }
                    }
                    if (showSettings) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("字号 " + fontSize.roundToInt(), style = MaterialTheme.typography.labelLarge)
                                Slider(value = fontSize, onValueChange = { fontSize = it }, valueRange = 14f..30f, modifier = Modifier.weight(1f))
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("背景", color = readerMuted, style = MaterialTheme.typography.labelMedium)
                                readerBackgrounds.forEachIndexed { index, color ->
                                    Box(
                                        Modifier.size(36.dp).clip(CircleShape).background(color)
                                            .selectable(selected = index == colorIndex, onClick = { colorIndex = index })
                                            .semantics { contentDescription = "背景色 " + (index + 1) },
                                    )
                                }
                            }
                        }
                    }
                    if (book != null && book.text.isNotEmpty()) {
                        val progress = seekProgress ?: (readingOffset.toFloat() / book.text.length).coerceIn(0f, 1f)
                        Row(
                            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 64.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Slider(
                                value = progress,
                                onValueChange = {
                                    seekProgress = it
                                    jumpTo((it * book.text.length).roundToInt(), preview = true)
                                },
                                onValueChangeFinished = {
                                    seekProgress?.let { jumpTo((it * book.text.length).roundToInt(), toEnd = it == 1f) }
                                },
                                enabled = book.starts.size > 1 || scroll.canScrollForward || scroll.canScrollBackward,
                                modifier = Modifier.weight(1f).semantics { contentDescription = "阅读进度" },
                            )
                            Text((progress * 100).toInt().toString() + "%", Modifier.width(46.dp).padding(start = 8.dp), color = readerMuted)
                        }
                    }
                }
                AnimatedVisibility(
                    visible = showContents,
                    modifier = Modifier.fillMaxSize(),
                    enter = slideInHorizontally { -it } + fadeIn(),
                    exit = slideOutHorizontally { -it } + fadeOut(),
                ) {
                    val contents = document?.contents.orEmpty()
                    val current = contents.lastOrNull { it.index <= readingOffset }
                    Row(Modifier.fillMaxSize()) {
                        Column(
                            Modifier.fillMaxHeight().fillMaxWidth(.82f)
                                .shadow(16.dp, RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp))
                                .background(Color(0xFFF0F1F4), RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp))
                                .safeDrawingPadding(),
                        ) {
                            Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(title, Modifier.weight(1f), maxLines = 1)
                                TextButton(onClick = { showContents = false }) { Text("完成") }
                            }
                            HorizontalDivider(color = Color(0xFFDADCE1))
                            Text("当前阅读至：" + (current?.title ?: "—"), Modifier.padding(horizontal = 22.dp, vertical = 16.dp), maxLines = 2)
                            if (contents.isEmpty()) {
                                Text("没有识别到目录索引或章节标题", Modifier.padding(horizontal = 22.dp, vertical = 12.dp), color = readerMuted)
                            }
                            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                                items(contents, key = { it.index }) { entry ->
                                    TextButton(
                                        onClick = {
                                            showContents = false
                                            selectedMatch = null
                                            jumpTo(entry.index)
                                        },
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                    ) {
                                        Text(entry.title, Modifier.fillMaxWidth(), maxLines = 2, color = if (current == entry) Color(0xFFD68B38) else readerInk)
                                    }
                                }
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black.copy(alpha = .38f)).clickable { showContents = false })
                    }
                }
                if (showSearch) {
                    document?.let { book ->
                        ReaderSearch(book.text, query, { query = it }, { showSearch = false }) { match ->
                            showSearch = false
                            selectedMatch = match
                            jumpTo(match.start)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderSearch(
    body: String,
    query: String,
    onQuery: (String) -> Unit,
    onClose: () -> Unit,
    onMatch: (ReaderMatch) -> Unit,
) {
    val term = query.trim()
    val focusRequester = remember { FocusRequester() }
    val result = key(term) {
        produceState<List<ReaderMatch>?>(null, body, term) {
            if (term.isBlank()) return@produceState
            delay(150)
            value = withContext(Dispatchers.Default) {
                buildList {
                    var cursor = 0
                    while (size <= 500) {
                        val start = body.indexOf(term, cursor, ignoreCase = true)
                        if (start < 0) break
                        val end = start + term.length
                        add(ReaderMatch(start, end))
                        cursor = end
                    }
                }
            }
        }.value
    }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    Surface(Modifier.fillMaxSize(), color = readerBackgrounds[0]) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(end = 14.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回阅读") }
                OutlinedTextField(
                    value = query,
                    onValueChange = onQuery,
                    modifier = Modifier.weight(1f).focusRequester(focusRequester),
                    label = { Text("搜索正文") },
                    singleLine = true,
                )
            }
            val message = when {
                term.isBlank() -> "输入要找的字词"
                result == null -> "正在搜索"
                result.isEmpty() -> "没有找到匹配内容"
                result.size > 500 -> "显示前 500 条，输入更具体的字词可缩小范围"
                else -> "找到 " + result.size + " 处"
            }
            Text(message, Modifier.padding(horizontal = 22.dp, vertical = 8.dp), color = readerMuted)
            key(term) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(result.orEmpty().take(500), key = { it.start }) { match ->
                        val snippet = remember(body, match) {
                            buildAnnotatedString {
                                val from = (match.start - 32).coerceAtLeast(0)
                                val to = (match.end + 64).coerceAtMost(body.length)
                                if (from > 0) append("…")
                                append(body.substring(from, match.start).replace('\n', ' '))
                                val highlightStart = length
                                append(body.substring(match.start, match.end).replace('\n', ' '))
                                addStyle(SpanStyle(background = readerHighlight), highlightStart, length)
                                append(body.substring(match.end, to).replace('\n', ' '))
                                if (to < body.length) append("…")
                            }
                        }
                        Text(
                            snippet,
                            Modifier.fillMaxWidth().clickable { onMatch(match) }.padding(horizontal = 22.dp, vertical = 14.dp),
                            color = readerInk,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

private data class ReaderMatch(val start: Int, val end: Int)
private data class ReaderTocEntry(val index: Int, val title: String)
private data class ReaderDocument(val text: String, val starts: IntArray, val contents: List<ReaderTocEntry>) {
    fun blockIndexAt(offset: Int): Int {
        val position = starts.binarySearch(offset)
        return if (position >= 0) position else (-position - 2).coerceAtLeast(0)
    }
}

private fun makeReaderDocument(raw: String): ReaderDocument {
    val text = raw.replace("\r\n", "\n").replace('\r', '\n')
    val lines = mutableListOf<String>()
    val lineStarts = mutableListOf<Int>()
    Regex("[^\n]+").findAll(text).forEach { line ->
        val trimmed = line.value.trim()
        if (trimmed.isNotEmpty()) {
            lines += trimmed
            lineStarts += line.range.first
        }
    }
    val contents = buildTableOfContents(lines).map { it.copy(index = lineStarts[it.index]) }
    val anchors = contents.map { it.index }.iterator()
    var nextHeading = if (anchors.hasNext()) anchors.next() else text.length
    val starts = mutableListOf<Int>()
    var start = 0
    while (start < text.length) {
        starts += start
        while (nextHeading <= start && anchors.hasNext()) nextHeading = anchors.next()
        if (nextHeading <= start) nextHeading = text.length
        val limit = minOf(start + 800, text.length, nextHeading)
        var end = limit
        if (limit < text.length && limit != nextHeading) {
            val floor = start + 400
            while (end > floor && text[end - 1] != '\n') end--
            if (end <= floor) end = limit
            if (text[end].isLowSurrogate() && text[end - 1].isHighSurrogate()) end--
        }
        start = end
    }
    return ReaderDocument(text, starts.toIntArray(), contents)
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
