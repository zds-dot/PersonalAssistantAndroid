package com.example.personalassistant

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.border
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
import java.io.File
import java.io.RandomAccessFile
import java.io.PushbackReader
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlin.math.roundToInt

private val readerBackgrounds = listOf(
    Color.White, Color.Black, markedGreen,
)
private val readerInk = Color.Black
private val readerMuted = Color.Black
private val readerHighlight = markedGreen

@Composable
internal fun TextAssetReaderDialog(asset: Asset, onClose: () -> Unit, onEdit: () -> Unit) {
    val context = LocalContext.current
    val title = asset.userLabel ?: asset.displayName
    var colorIndex by rememberSaveable { mutableIntStateOf(0) }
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
    // Reload the file when returning from the editor so saved changes show up without leaving the reader.
    var reloadKey by remember { mutableIntStateOf(0) }
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) reloadKey++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(asset.uri, reloadKey) {
        if (reloadKey > 0) {
            document = null
            selectedMatch = null
        }
        var cacheFile: File? = null
        try {
            withContext(Dispatchers.IO) {
                // Headings marked as 大目录 / 小目录 in the TXT editor become table-of-contents entries.
                val editorHeadings: Map<String, String> = runCatching {
                    val file = File(File(context.filesDir, "txt_formats"), "${asset.id}.json")
                    if (!file.exists()) emptyMap() else {
                        val array = org.json.JSONObject(file.readText(Charsets.UTF_8)).optJSONArray("headings")
                        buildMap {
                            if (array != null) for (i in 0 until array.length()) {
                                val item = array.optJSONObject(i) ?: continue
                                val title = item.optString("t").trim()
                                if (title.isNotEmpty()) put(title, item.optString("l"))
                            }
                        }
                    }
                }.getOrDefault(emptyMap())
                val cache = File.createTempFile("reader-", ".txt", context.cacheDir)
                cacheFile = cache
                val input = context.contentResolver.openInputStream(Uri.parse(asset.uri))?.buffered()
                    ?: throw IOException("无法读取这个 TXT 文件，请检查文件权限")
                input.use {
                    val charset = detectReaderCharset(input)
                    PushbackReader(input.reader(charset).buffered(), 4096).use { reader ->
                        cache.outputStream().buffered().writer(Charsets.UTF_16BE).use { writer ->
                            val prefix = StringBuilder()
                            val starts = mutableListOf<Int>()
                            val laterHeadings = mutableListOf<ReaderTocEntry>()
                            val editorToc = mutableListOf<ReaderTocEntry>()
                            val line = StringBuilder()
                            var lineStart = 0
                            var position = 0
                            var previewPublished = false
                            val buffer = CharArray(4096)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                var count = 0
                                while (count < buffer.size) {
                                    val read = reader.read(buffer, count, buffer.size - count)
                                    if (read < 0) break
                                    count += read
                                }
                                if (count == 0) break
                                if (count == buffer.size && (buffer[count - 1].isHighSurrogate() || buffer[count - 1] == '\r')) {
                                    reader.unread(buffer[--count].code)
                                }
                                // Keep a URL or address together across reader blocks.
                                if (count >= 2048 && !buffer[count - 1].isWhitespace()) {
                                    var cut = count
                                    while (cut > 0 && !buffer[cut - 1].isWhitespace() && buffer[cut - 1] !in "，。！？；、") cut--
                                    if (cut in 1 until count && (cut until count).any { buffer[it] in ".@:/0123456789" }) {
                                        reader.unread(buffer, cut, count - cut)
                                        count = cut
                                    }
                                }
                                val block = String(buffer, 0, count).replace("\r\n", "\n").replace('\r', '\n')
                                starts += position
                                writer.write(block)
                                if (prefix.length < 256_000) prefix.append(block)
                                block.forEachIndexed { index, char ->
                                    if (char == '\n') {
                                        val heading = line.toString().trim()
                                        if (heading.isNotEmpty() && editorHeadings.containsKey(heading) && heading.length <= 120) {
                                            // 小目录 (h2) is indented under 大目录 (h1) in the table of contents.
                                            editorToc += ReaderTocEntry(lineStart, if (editorHeadings[heading] == "h2") "　　$heading" else heading)
                                        }
                                        if (lineStart >= 256_000 && laterHeadings.size < 500 && heading.length <= 80 && readerChapter.matches(heading)) {
                                            laterHeadings += ReaderTocEntry(lineStart, heading)
                                        }
                                        line.clear()
                                        lineStart = position + index + 1
                                    } else if (line.length <= 160) {
                                        line.append(char)
                                    }
                                }
                                position += block.length
                                if (!previewPublished && position >= 24_000) {
                                    writer.flush()
                                    val preview = ReaderDocument(cache, position, starts.toIntArray(), emptyList(), complete = false)
                                    withContext(Dispatchers.Main) { document = preview }
                                    previewPublished = true
                                }
                            }
                            // A heading on the very last line has no trailing newline; still pick it up.
                            run {
                                val lastLine = line.toString().trim()
                                if (lastLine.isNotEmpty() && editorHeadings.containsKey(lastLine) && lastLine.length <= 120) {
                                    editorToc += ReaderTocEntry(lineStart, if (editorHeadings[lastLine] == "h2") "　　$lastLine" else lastLine)
                                }
                            }
                            val contents = (editorToc + readContents(prefix.toString()) + laterHeadings).distinctBy { it.index }.sortedBy { it.index }
                            writer.flush()
                            val loaded = ReaderDocument(cache, position, starts.toIntArray(), contents.distinctBy { it.index }, complete = true)
                            withContext(Dispatchers.Main) { document = loaded }
                        }
                    }
                }
            }
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            document = null
            error = failure.message ?: "文件读取失败"
        } finally {
            cacheFile?.delete()
        }
    }

    fun jumpTo(offset: Int, toEnd: Boolean = false, preview: Boolean = false) {
        val book = document ?: return
        if (book.length == 0) return
        val target = offset.coerceIn(0, (book.length - 1))
        val index = book.blockIndexAt(target)
        seekJob?.cancel()
        seekJob = scope.launch {
            scroll.scrollToItem(index)
            if (preview) return@launch
            val layout = withTimeoutOrNull(750L) {
                snapshotFlow { blockLayouts[index] }.filterNotNull().first { it.layoutInput.text.isNotEmpty() }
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
            if (scroll.canScrollBackward && !scroll.canScrollForward) return@derivedStateOf book.length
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
        val readerInk = if (readerBackgrounds[colorIndex.coerceIn(readerBackgrounds.indices)] == Color.Black) Color.White else Color.Black
        val readerMuted = readerInk
        Surface(Modifier.fillMaxSize(), color = readerBackgrounds[colorIndex.coerceIn(readerBackgrounds.indices)], contentColor = readerInk) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Row(
                        Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                        Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(enabled = document?.complete == true, onClick = { showContents = true }) { Text("目录") }
                        IconButton(enabled = document?.complete == true, onClick = { showSearch = true }) {
                            Icon(Icons.Default.Search, "搜索正文")
                        }
                        IconButton(onClick = { showSettings = !showSettings }) {
                            Icon(Icons.Default.Settings, "阅读设置")
                        }
                    }
                    val book = document
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when {
                            error != null -> Text(error.orEmpty(), Modifier.align(Alignment.Center).padding(28.dp), color = readerInk)
                            book == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = readerMuted)
                            book.length == 0 -> Text("这个文件没有正文", Modifier.align(Alignment.Center), color = readerMuted)
                            else -> LazyColumn(
                                state = scroll,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 26.dp, vertical = 12.dp),
                            ) {
                                items(count = book.starts.size) { index ->
                                    val start = book.starts[index]
                                    val end = book.starts.getOrNull(index + 1) ?: book.length
                                    val block by produceState("", book.file, start, end) {
                                        value = withContext(Dispatchers.IO) {
                                            try { book.read(start, end) } catch (_: IOException) { "" }
                                        }
                                    }
                                    val display = if (index < book.starts.lastIndex) block.removeSuffix("\n") else block
                                    val displayEnd = start + display.length
                                    val body = remember(display, start, selectedMatch, colorIndex) {
                                        buildAnnotatedString {
                                            append(display)
                                            markTxtTargets(display, readerBackgrounds[colorIndex.coerceIn(readerBackgrounds.indices)] == Color.Black)
                                            selectedMatch?.let { match ->
                                                val from = maxOf(start, match.start)
                                                val to = minOf(displayEnd, match.end)
                                                if (from < to) addStyle(SpanStyle(color = Color.Black, background = readerHighlight), from - start, to - start)
                                            }
                                        }
                                    }
                                    DisposableEffect(index) {
                                        onDispose { blockLayouts.remove(index) }
                                    }
                                    Text(
                                        text = body,
                                        // Long-pressing the reading content opens the TXT edit page.
                                        modifier = Modifier.fillMaxWidth().pointerInput(index, book, display, onEdit) {
                                            detectTapGestures(onLongPress = { onEdit() }, onTap = { point ->
                                                blockLayouts[index]?.openTxtTarget(context, point)
                                            })
                                        },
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
                                        Modifier.size(36.dp).border(if (index == colorIndex) 4.dp else 1.dp, readerInk, CircleShape).padding(5.dp).clip(CircleShape).background(color)
                                            .selectable(selected = index == colorIndex, onClick = { colorIndex = index })
                                            .semantics { contentDescription = "背景色 " + (index + 1) },
                                    )
                                }
                            }
                        }
                    }
                    if (showSettings && book?.complete == true && book.length > 0) {
                        val progress = seekProgress ?: (readingOffset.toFloat() / book.length).coerceIn(0f, 1f)
                        Row(
                            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 64.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Slider(
                                value = progress,
                                onValueChange = {
                                    seekProgress = it
                                    jumpTo((it * book.length).roundToInt(), preview = true)
                                },
                                onValueChangeFinished = {
                                    seekProgress?.let { jumpTo((it * book.length).roundToInt(), toEnd = it == 1f) }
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
                                .background(readerBackgrounds[colorIndex.coerceIn(readerBackgrounds.indices)], RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp))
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
                                        Text(entry.title, Modifier.fillMaxWidth(), maxLines = 2, color = if (current == entry && readerInk == Color.White) markedGreen else readerInk)
                                    }
                                }
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black.copy(alpha = .38f)).clickable { showContents = false })
                    }
                }
                if (showSearch) {
                    document?.let { book ->
                        ReaderSearch(book, query, { query = it }, { showSearch = false }) { match ->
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
    book: ReaderDocument,
    query: String,
    onQuery: (String) -> Unit,
    onClose: () -> Unit,
    onMatch: (ReaderMatch) -> Unit,
) {
    val term = query.trim().take(256)
    val focusRequester = remember { FocusRequester() }
    val result = key(term) {
        produceState<List<ReaderMatch>?>(null, book, term) {
            if (term.isBlank()) return@produceState
            delay(150)
            value = withContext(Dispatchers.IO) { book.search(term) }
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
                        val snippet = remember(match) {
                            buildAnnotatedString {
                                append(match.snippet)
                                addStyle(SpanStyle(background = readerHighlight), match.highlightStart, match.highlightStart + match.end - match.start)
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

private data class ReaderMatch(val start: Int, val end: Int, val snippet: String, val highlightStart: Int)
private data class ReaderTocEntry(val index: Int, val title: String)
private data class ReaderDocument(
    val file: File, val length: Int, val starts: IntArray, val contents: List<ReaderTocEntry>, val complete: Boolean,
) {
    fun blockIndexAt(offset: Int): Int {
        val position = starts.binarySearch(offset)
        return if (position >= 0) position else (-position - 2).coerceAtLeast(0)
    }

    fun read(from: Int, to: Int): String = RandomAccessFile(file, "r").use { it.readText(from, to) }

    suspend fun search(term: String): List<ReaderMatch> = RandomAccessFile(file, "r").use { input ->
        buildList {
            var cursor = 0
            while (cursor < length && size <= 500) {
                currentCoroutineContext().ensureActive()
                val next = minOf(cursor + 32_768, length)
                val window = input.readText(cursor, minOf(next + term.length - 1, length))
                var index = window.indexOf(term, ignoreCase = true)
                var resume = next
                while (index >= 0 && cursor + index < next && size <= 500) {
                    val start = cursor + index
                    val end = start + term.length
                    val from = (start - 32).coerceAtLeast(0)
                    val to = minOf(end + 64, length)
                    val snippet = input.readText(from, to).replace('\n', ' ')
                    add(ReaderMatch(start, end, snippet, start - from))
                    index = window.indexOf(term, startIndex = index + term.length, ignoreCase = true)
                    resume = maxOf(resume, end)
                }
                cursor = resume
            }
        }
    }
}

private fun RandomAccessFile.readText(from: Int, to: Int): String {
    seek(from * 2L)
    val bytes = ByteArray((to - from) * 2)
    readFully(bytes)
    return bytes.toString(Charsets.UTF_16BE)
}

private fun detectReaderCharset(input: java.io.BufferedInputStream): Charset {
    input.mark(8192)
    val sample = ByteArray(8192)
    var count = 0
    while (count < sample.size) {
        val read = input.read(sample, count, sample.size - count)
        if (read < 0) break
        count += read
    }
    input.reset()
    val bytes = sample.copyOf(count)
    val bom = when {
        bytes.startsWith(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())) -> Charsets.UTF_8 to 3
        bytes.startsWith(byteArrayOf(0xFF.toByte(), 0xFE.toByte())) -> Charsets.UTF_16LE to 2
        bytes.startsWith(byteArrayOf(0xFE.toByte(), 0xFF.toByte())) -> Charsets.UTF_16BE to 2
        else -> null
    }
    if (bom != null) {
        input.skip(bom.second.toLong())
        return bom.first
    }
    val evenZeros = bytes.indices.count { it % 2 == 0 && bytes[it] == 0.toByte() }
    val oddZeros = bytes.indices.count { it % 2 != 0 && bytes[it] == 0.toByte() }
    if (oddZeros > 4 && oddZeros > evenZeros * 4) return Charsets.UTF_16LE
    if (evenZeros > 4 && evenZeros > oddZeros * 4) return Charsets.UTF_16BE
    val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
    val result = decoder.decode(ByteBuffer.wrap(bytes), java.nio.CharBuffer.allocate(count), count < sample.size)
    return if (result.isError) Charset.forName("GB18030") else Charsets.UTF_8
}

private fun readContents(text: String): List<ReaderTocEntry> {
    val matches = Regex("[^\n]+").findAll(text).filter { it.value.isNotBlank() }.toList()
    return buildTableOfContents(matches.map { it.value.trim() }).map { entry ->
        entry.copy(index = matches[entry.index].range.first)
    }
}

private val readerChapter = Regex("^(第[零〇一二两三四五六七八九十百千万\\d]+[章节回卷篇部集].{0,80}|卷[之第]?[零〇一二两三四五六七八九十百千万\\d]+[：:].{0,80}|[一二三四五六七八九十]+[.、． ]+.{1,90}|序章|楔子|前言|后记|附录|Chapter\\s+[\\dIVXLC]+.*|Part\\s+[\\dIVXLC]+.*|\\d{1,4}[.、． ]+\\S.{0,80})$", RegexOption.IGNORE_CASE)

private fun buildTableOfContents(paragraphs: List<String>): List<ReaderTocEntry> {
    val recognized = paragraphs.mapIndexedNotNull { index, line ->
        val title = line.trim().removePrefix("#").trim()
        if (title.length <= 80 && readerChapter.matches(title)) ReaderTocEntry(index, title) else null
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

private fun ByteArray.startsWith(prefix: ByteArray): Boolean = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
