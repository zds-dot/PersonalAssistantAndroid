package com.example.personalassistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.room.Room
import com.example.personalassistant.data.Asset
import com.example.personalassistant.data.AssetRepository
import com.example.personalassistant.data.AssistantDatabase
import com.example.personalassistant.data.SemanticIndexWorker
import com.example.personalassistant.data.assetChunksMigration
import com.example.personalassistant.data.imageDescriptionMigration
import com.example.personalassistant.data.imageLabelsMigration
import com.example.personalassistant.data.searchableTextMigration
import com.example.personalassistant.data.sourceFolderMigration
import com.example.personalassistant.data.splitOfficeMigration
import com.example.personalassistant.data.visualDescriptionMigration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

private const val EDITOR_BASE_FONT_PX = 18
private val editorPaper = Color(0xFFF3F0E5)
private val editorInk = Color(0xFF302D27)
private val editorMuted = Color(0xFF716A5C)
private val editorToolbar = Color(0xFFEDE8D8)

// Font size levels 1..7 mapped to pixels (level 3 = body text).
private val editorFontSizes = intArrayOf(12, 15, 18, 21, 25, 30, 36)

/**
 * TXT editor opened by long-pressing the reading page.
 * Plain text is written back to the original .txt file on 确认; rich formatting
 * (bold / italic / underline / color / font size / alignment / 大目录 / 小目录) lives in a local sidecar.
 */
@Composable
internal fun TxtEditorScreen(
    asset: Asset,
    repository: AssetRepository,
    onClose: () -> Unit,
    onSaved: (Asset) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val title = asset.userLabel ?: asset.displayName
    var webView by remember { mutableStateOf<WebView?>(null) }
    var html by remember(asset.id) { mutableStateOf<String?>(null) }
    var originalText by remember(asset.id) { mutableStateOf("") }
    var error by remember(asset.id) { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var dirty by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var charCount by remember { mutableIntStateOf(0) }
    var fontSizeLevel by remember { mutableIntStateOf(3) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    fun runJs(script: String, onResult: ((String?) -> Unit)? = null) {
        val view = webView ?: return
        view.evaluateJavascript(script, if (onResult == null) null else { raw -> onResult(decodeJsString(raw)) })
    }

    /** Runs a formatting command from the page script; shows a hint when nothing is selected. */
    fun runFormat(script: String) {
        runJs(script) { result ->
            when (result) {
                "no-selection" -> toast("请先长按选中要设置的文字")
                "ok" -> dirty = true
            }
        }
    }

    fun copySelection() {
        runJs("Ed.copyText()") { text ->
            if (text.isNullOrEmpty()) {
                toast("请先长按选中要复制的文字")
            } else {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("文本", text))
                toast("已复制")
            }
        }
    }

    fun pasteClipboard() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.let { clip ->
            if (clip.itemCount > 0) clip.getItemAt(0).coerceToText(context)?.toString() else null
        }.orEmpty()
        if (text.isEmpty()) {
            toast("剪贴板里没有可粘贴的文字")
            return
        }
        runFormat("Ed.pasteText(" + JSONObject.quote(text) + ")")
    }

    fun requestClose() {
        if (dirty && !saving) confirmDiscard = true else onClose()
    }

    fun handleSavePayload(payloadJson: String?) {
        if (!saving) return
        val payload = runCatching { if (payloadJson.isNullOrBlank()) null else JSONObject(payloadJson) }.getOrNull()
        if (payload == null) {
            saving = false
            toast("读取编辑内容失败，请重试")
            return
        }
        val newText = normalizeEditedText(payload.optString("text"), originalText)
        val newHtml = payload.optString("html")
        val headings = payload.optJSONArray("headings")
        val textChanged = newText != originalText
        scope.launch {
            try {
                val updated = withContext(Dispatchers.IO) {
                    // Formatting-only edits keep the TXT untouched; only the local sidecar changes.
                    val saved = if (textChanged) repository.saveTextAsset(asset, newText) else asset
                    saveEditorSidecar(context, asset.id, newText, newHtml, headings)
                    if (textChanged) runCatching { repository.indexTextAssets(listOf(asset.id)) }
                    saved
                }
                if (textChanged) SemanticIndexWorker.enqueue(context)
                saving = false
                dirty = false
                onSaved(updated)
                onClose()
            } catch (e: Exception) {
                saving = false
                toast(e.message ?: "保存失败")
            }
        }
    }

    fun save() {
        val view = webView ?: return
        if (saving) return
        saving = true
        // Payload goes through the JS bridge (in-process), so large novels are not limited by Binder.
        runJs("Ed.savePayload()") { result ->
            if (result == "no-editor") {
                saving = false
                toast("读取编辑内容失败，请重试")
            }
        }
    }

    LaunchedEffect(asset.id) {
        try {
            val loaded = withContext(Dispatchers.IO) { loadTxtEditorContent(context, asset) }
            originalText = loaded.first
            charCount = loaded.first.count { !it.isWhitespace() }
            html = loaded.second
        } catch (e: Exception) {
            error = e.message ?: "无法读取这个 TXT 文件"
        }
    }

    LaunchedEffect(html, webView) {
        val view = webView ?: return@LaunchedEffect
        val content = html ?: return@LaunchedEffect
        view.loadDataWithBaseURL(null, content, "text/html", "utf-8", null)
    }

    // Polling only reads a cheap counter; the heavy innerText length is fetched after real edits.
    LaunchedEffect(webView) {
        var lastEdits = -1
        while (true) {
            delay(1000)
            val view = webView ?: break
            view.evaluateJavascript("String(window.__edits||0)") { raw ->
                val edits = decodeJsString(raw)?.toIntOrNull() ?: 0
                if (edits != lastEdits) {
                    lastEdits = edits
                    if (edits > 0) dirty = true
                    view.evaluateJavascript("String((document.getElementById('editor')||document.body).innerText.length)") { lengthRaw ->
                        decodeJsString(lengthRaw)?.toIntOrNull()?.let { if (it > 0 || charCount == 0) charCount = it }
                    }
                }
            }
        }
    }

    BackHandler { requestClose() }
    Surface(Modifier.fillMaxSize(), color = editorPaper) {
        // Full-screen Activity + adjustResize: imePadding keeps the toolbar sitting right above the keyboard.
        Column(Modifier.fillMaxSize().imePadding().statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { requestClose() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "取消编辑") }
                Column(Modifier.weight(1f)) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, color = editorInk)
                    Text("长按进入的 TXT 编辑页 · $charCount 字", style = MaterialTheme.typography.labelSmall, color = editorMuted)
                }
                TextButton(onClick = { save() }, enabled = !loading && error == null && !saving) {
                    Text(if (saving) "保存中…" else "确认", fontWeight = FontWeight.SemiBold)
                }
            }
            HorizontalDivider(color = Color(0xFFD9D3C2))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    error != null -> Text(error.orEmpty(), Modifier.align(Alignment.Center).padding(24.dp), color = Color(0xFF7B392F))
                    html == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = editorMuted)
                    else -> AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                isFocusable = true
                                isFocusableInTouchMode = true
                                addJavascriptInterface(
                                    EditorJsBridge(
                                        onPayload = { payload -> mainHandler.post { handleSavePayload(payload) } },
                                        onError = { message -> mainHandler.post {
                                            if (saving) { saving = false; toast(message.ifBlank { "读取编辑内容失败，请重试" }) }
                                        } },
                                    ),
                                    "AndroidEditor",
                                )
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = false
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                setBackgroundColor(AndroidColor.parseColor("#F3F0E5"))
                                // Tapping the content gives the WebView focus and raises the soft keyboard.
                                setOnTouchListener { v, event ->
                                    if (event.action == android.view.MotionEvent.ACTION_DOWN) {
                                        v.requestFocus()
                                        v.requestFocusFromTouch()
                                    } else if (event.action == android.view.MotionEvent.ACTION_UP) {
                                        v.postDelayed({
                                            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                                            imm.showSoftInput(v, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                                        }, 120)
                                    }
                                    false
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(view: WebView, url: String?) {
                                        view.requestFocus()
                                        loading = false
                                        dirty = false
                                    }
                                }
                                webView = this
                            }
                        },
                    )
                }
            }
            HorizontalDivider(color = Color(0xFFD9D3C2))
            Surface(color = editorToolbar) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EditorToolButton("B", bold = true) { runFormat("Ed.bold()") }
                        EditorToolButton("I", italic = true) { runFormat("Ed.italic()") }
                        EditorToolButton("U", underline = true) { runFormat("Ed.underline()") }
                        EditorToolButton("A−") {
                            val level = (fontSizeLevel - 1).coerceAtLeast(1)
                            fontSizeLevel = level
                            runFormat("Ed.size(${editorFontSizes[level - 1]})")
                        }
                        Text("字号 $fontSizeLevel", style = MaterialTheme.typography.labelSmall, color = editorMuted)
                        EditorToolButton("A+") {
                            val level = (fontSizeLevel + 1).coerceAtMost(7)
                            fontSizeLevel = level
                            runFormat("Ed.size(${editorFontSizes[level - 1]})")
                        }
                        EditorToolButton("清除格式") { runFormat("Ed.clearFormat()") }
                        EditorToolButton("大目录") { runFormat("Ed.block('h1')") }
                        EditorToolButton("小目录") { runFormat("Ed.block('h2')") }
                        EditorToolButton("正文") { runFormat("Ed.block('div')") }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EditorToolButton("左对齐") { runFormat("Ed.align('left')") }
                        EditorToolButton("居中") { runFormat("Ed.align('center')") }
                        EditorToolButton("右对齐") { runFormat("Ed.align('right')") }
                        EditorToolButton("撤销") { runFormat("Ed.undo()") }
                        EditorToolButton("重做") { runFormat("Ed.redo()") }
                        EditorToolButton("复制") { copySelection() }
                        EditorToolButton("粘贴") { pasteClipboard() }
                        EditorToolButton("全选") { runJs("Ed.selectAll()"); dirty = true }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("文字颜色", style = MaterialTheme.typography.labelSmall, color = editorMuted)
                        listOf(
                            "默认" to "#302D27",
                            "红" to "#C62828",
                            "橙" to "#E65100",
                            "黄" to "#B58900",
                            "绿" to "#2E7D32",
                            "青" to "#00796B",
                            "蓝" to "#1565C0",
                            "紫" to "#6A1B9A",
                            "粉" to "#C2185B",
                            "棕" to "#6D4C41",
                            "灰" to "#616161",
                        ).forEach { (name, hex) ->
                            EditorColorDot(name, hex) { runFormat("Ed.color('$hex')") }
                        }
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("放弃修改？") },
            text = { Text("当前修改还没有保存，返回后会丢失。") },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; dirty = false; onClose() }) {
                    Text("放弃修改", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("继续编辑") } },
        )
    }
}

@Composable
private fun EditorColorDot(name: String, hex: String, onClick: () -> Unit) {
    val color = runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(editorInk)
    Box(
        Modifier.size(30.dp).clip(CircleShape).background(color)
            .clickable(onClick = onClick)
            .semantics { contentDescription = "文字颜色 $name" },
        contentAlignment = Alignment.Center,
    ) {
        if (name == "默认") Text("A", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun EditorToolButton(
    label: String,
    bold: Boolean = false,
    italic: Boolean = false,
    underline: Boolean = false,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier = Modifier.heightIn(min = 34.dp),
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
            textDecoration = if (underline) TextDecoration.Underline else null,
        )
    }
}

/** Receives large save payloads from the editor page in-process (no Binder size limit). */
private class EditorJsBridge(
    private val onPayload: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    @android.webkit.JavascriptInterface
    fun onSavePayload(payload: String) = onPayload(payload)

    @android.webkit.JavascriptInterface
    fun onSaveError(message: String) = onError(message)
}

private fun decodeJsString(raw: String?): String? = runCatching {
    if (raw.isNullOrBlank() || raw == "null") null else JSONTokener(raw).nextValue() as? String
}.getOrNull()

private fun normalizeEditedText(raw: String, original: String): String {
    var text = raw.replace("\r\n", "\n").replace('\r', '\n').replace('\u00A0', ' ')
    text = text.trimEnd('\n')
    val trailingNewlines = original.length - original.trimEnd('\n').length
    if (trailingNewlines > 0 && text.isNotEmpty()) text += "\n".repeat(trailingNewlines)
    return text
}

private fun sidecarFile(context: Context, assetId: Long): File {
    val dir = File(context.filesDir, "txt_formats").apply { mkdirs() }
    return File(dir, "$assetId.json")
}

private fun textHash(text: String): String = MessageDigest.getInstance("MD5")
    .digest(text.toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }

private fun saveEditorSidecar(context: Context, assetId: Long, text: String, html: String, headings: org.json.JSONArray?) {
    val payload = JSONObject().put("hash", textHash(text)).put("html", html)
    if (headings != null) payload.put("headings", headings)
    sidecarFile(context, assetId).writeText(payload.toString(), Charsets.UTF_8)
}

private fun loadTxtEditorContent(context: Context, asset: Asset): Pair<String, String> {
    val uri = Uri.parse(asset.uri)
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: throw IOException("无法读取这个 TXT 文件，请检查文件权限")
    val text = decodeTxtBytes(bytes).replace("\r\n", "\n").replace('\r', '\n')
    val saved = runCatching {
        val file = sidecarFile(context, asset.id)
        if (file.exists()) JSONObject(file.readText(Charsets.UTF_8)) else null
    }.getOrNull()
    val innerHtml = if (saved != null && saved.optString("hash") == textHash(text) && saved.optString("html").isNotBlank()) {
        saved.getString("html")
    } else {
        buildEditorInnerHtml(text)
    }
    return text to buildEditorDocument(innerHtml)
}

private fun decodeTxtBytes(bytes: ByteArray): String {
    val bom = when {
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> Charsets.UTF_8 to 3
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
        else -> null
    }
    if (bom != null) return String(bytes, bom.second, bytes.size - bom.second, bom.first)
    val sampleSize = minOf(bytes.size, 8192)
    val evenZeros = (0 until sampleSize).count { it % 2 == 0 && bytes[it] == 0.toByte() }
    val oddZeros = (0 until sampleSize).count { it % 2 != 0 && bytes[it] == 0.toByte() }
    if (oddZeros > 4 && oddZeros > evenZeros * 4) return String(bytes, Charsets.UTF_16LE)
    if (evenZeros > 4 && evenZeros > oddZeros * 4) return String(bytes, Charsets.UTF_16BE)
    val charset: Charset = run {
        val sample = bytes.copyOf(sampleSize)
        val strict = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        // decode(in, out, endOfInput) reports malformed input through CoderResult instead of throwing.
        val result = runCatching { strict.decode(ByteBuffer.wrap(sample), CharBuffer.allocate(sampleSize + 4), sampleSize < bytes.size) }.getOrNull()
        if (result != null && !result.isError) Charsets.UTF_8 else Charset.forName("GB18030")
    }
    return String(bytes, charset)
}

private fun buildEditorInnerHtml(text: String): String = buildString {
    for (line in text.split("\n")) {
        append("<div>")
        if (line.isEmpty()) append("<br>") else append(escapeEditorHtml(line))
        append("</div>")
    }
}

private fun buildEditorDocument(innerHtml: String): String = """<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1.0"><style>
html,body{margin:0;padding:0;background:#F3F0E5;-webkit-text-size-adjust:100%;}
#editor{min-height:100vh;box-sizing:border-box;padding:16px 20px 48px;font-family:sans-serif;font-size:${EDITOR_BASE_FONT_PX}px;line-height:1.85;color:#302D27;outline:none;white-space:pre-wrap;word-break:break-word;}
#editor div{margin:0;}
#editor h1{font-size:1.7em;font-weight:700;line-height:1.45;margin:18px 0 10px;}
#editor h2{font-size:1.35em;font-weight:700;line-height:1.5;margin:14px 0 8px;}
</style></head><body><div id="editor" contenteditable="true" spellcheck="false">$innerHtml</div><script>$EDITOR_SCRIPT</script></body></html>"""

/**
 * Self-contained editor engine. Formatting is done by editing the DOM directly on the last known
 * in-editor selection (instead of execCommand), because Android WebView drops/collapses the
 * selection as soon as a native toolbar button takes focus.
 */
private const val EDITOR_SCRIPT = """
(function(){
  function root(){ return document.getElementById('editor') || document.body; }
  function sel(){ return window.getSelection(); }
  window.__edits = window.__edits || 0;
  window.__history = [root().innerHTML];
  window.__index = 0;

  function saveSelection(){
    try {
      var s = sel(); var e = root();
      if (s && s.rangeCount > 0 && s.anchorNode && e.contains(s.anchorNode)) {
        var nr = s.getRangeAt(0);
        if (!nr.collapsed) { window.__savedRange = nr.cloneRange(); window.__hasSel = true; }
        else if (!window.__hasSel) { window.__savedRange = nr.cloneRange(); }
      }
    } catch (err) {}
  }
  document.addEventListener('selectionchange', saveSelection);
  // A real touch inside the editor resets the selection state; native toolbar taps don't reach this listener,
  // so a text selection survives losing WebView focus when a toolbar button is pressed.
  document.addEventListener('touchstart', function(){ window.__hasSel = false; }, true);
  document.addEventListener('input', function(){ window.__edits = (window.__edits || 0) + 1; }, true);

  function pushHistory(){
    var e = root();
    window.__history = window.__history.slice(0, window.__index + 1);
    window.__history.push(e.innerHTML);
    if (window.__history.length > 60) window.__history.shift();
    window.__index = window.__history.length - 1;
  }
  function afterChange(){
    pushHistory();
    window.__edits = (window.__edits || 0) + 1;
  }
  function restore(){
    var r = window.__savedRange; var s = sel();
    if (r && s) { try { s.removeAllRanges(); s.addRange(r); } catch (err) {} }
    return r;
  }
  function setSelectionRange(nr){
    var s = sel();
    s.removeAllRanges(); s.addRange(nr);
    window.__savedRange = nr.cloneRange();
  }

  function textNodesInRange(r){
    var e = root(); var out = [];
    var w = document.createTreeWalker(e, NodeFilter.SHOW_TEXT, null);
    var n;
    while ((n = w.nextNode())) {
      if (!n.textContent || !n.textContent.length) continue;
      if (r.intersectsNode(n)) {
        var st = (n === r.startContainer) ? r.startOffset : 0;
        var en = (n === r.endContainer) ? r.endOffset : n.textContent.length;
        if (en > st) out.push({node:n, start:st, end:en});
      }
    }
    return out;
  }

  function applyInline(css, onCheck, offCss){
    var r = restore();
    if (!r) return 'no-selection';
    var nodes = textNodesInRange(r);
    if (!nodes.length) return 'no-selection';
    var cssToUse = css;
    if (onCheck && offCss) {
      var allOn = true;
      for (var k = 0; k < nodes.length; k++) {
        var el = nodes[k].node.parentElement;
        if (!el || !onCheck(getComputedStyle(el))) { allOn = false; break; }
      }
      if (allOn) cssToUse = offCss;
    }
    var first = null, last = null;
    for (var i = 0; i < nodes.length; i++) {
      var it = nodes[i];
      var node = it.node;
      if (it.end < node.textContent.length) node.splitText(it.end);
      var mid = node;
      if (it.start > 0) mid = node.splitText(it.start);
      var span = document.createElement('span');
      span.setAttribute('style', cssToUse);
      mid.parentNode.insertBefore(span, mid);
      span.appendChild(mid);
      if (!first) first = span;
      last = span;
    }
    var nr = document.createRange();
    nr.setStart(first.firstChild, 0);
    nr.setEnd(last.lastChild, last.lastChild.textContent.length);
    setSelectionRange(nr);
    afterChange();
    return 'ok';
  }

  function blocksForRange(r){
    var e = root(); var ch = e.children; var blocks = [];
    if (r.collapsed) {
      var blk = null;
      if (r.startContainer === e) blk = ch[Math.min(r.startOffset, ch.length - 1)] || null;
      else { var cur = r.startContainer; while (cur && cur.parentNode !== e) cur = cur.parentNode; blk = (cur && cur.parentNode === e) ? cur : null; }
      if (blk) blocks.push(blk);
    } else {
      for (var i = 0; i < ch.length; i++) if (r.intersectsNode(ch[i])) blocks.push(ch[i]);
      if (blocks.length > 1) {
        var sb = blocks[0], eb = blocks[blocks.length - 1];
        if (sb.contains(r.startContainer) && r.startContainer.nodeType === 3 && r.startOffset >= r.startContainer.textContent.length) blocks.shift();
        if (blocks.length > 1 && eb.contains(r.endContainer) && r.endContainer.nodeType === 3 && r.endOffset === 0) blocks.pop();
      }
    }
    return blocks;
  }
  function selectBlocks(first, last){
    var nr = document.createRange();
    nr.setStartBefore(first); nr.setEndAfter(last);
    setSelectionRange(nr);
  }

  window.Ed = {
    bold: function(){
      return applyInline('font-weight: 700', function(cs){ var w = cs.fontWeight; return w === 'bold' || parseInt(w, 10) >= 600; }, 'font-weight: 400');
    },
    italic: function(){
      return applyInline('font-style: italic', function(cs){ return cs.fontStyle === 'italic' || cs.fontStyle === 'oblique'; }, 'font-style: normal');
    },
    underline: function(){
      return applyInline('text-decoration: underline', function(cs){ return (cs.textDecorationLine || cs.textDecoration || '').indexOf('underline') >= 0; }, 'text-decoration: none');
    },
    color: function(hex){
      return applyInline('color: ' + hex);
    },
    size: function(px){
      return applyInline('font-size: ' + px + 'px');
    },
    align: function(side){
      var r = restore(); if (!r) return 'no-selection';
      var blocks = blocksForRange(r);
      if (!blocks.length) return 'no-selection';
      for (var i = 0; i < blocks.length; i++) { blocks[i].style.textAlign = side; }
      selectBlocks(blocks[0], blocks[blocks.length - 1]);
      afterChange();
      return 'ok';
    },
    block: function(tag){
      var r = restore(); if (!r) return 'no-selection';
      var e = root();
      var blocks = blocksForRange(r);
      if (!blocks.length) { if (!e.children.length) return 'no-selection'; blocks = [e.children[0]]; }
      var first = null, last = null;
      for (var i = 0; i < blocks.length; i++) {
        var b = blocks[i]; var t;
        if (b.tagName.toLowerCase() === tag) { t = b; }
        else { t = document.createElement(tag); t.innerHTML = b.innerHTML || '<br>'; b.parentNode.replaceChild(t, b); }
        if (!first) first = t; last = t;
      }
      selectBlocks(first, last);
      afterChange();
      return 'ok';
    },
    clearFormat: function(){
      var r = restore(); if (!r) return 'no-selection';
      var blocks = blocksForRange(r);
      if (!blocks.length) return 'no-selection';
      var first = null, last = null;
      for (var i = 0; i < blocks.length; i++) {
        var b = blocks[i];
        var text = b.innerText || b.textContent || '';
        var d = document.createElement('div');
        d.textContent = text;
        b.parentNode.replaceChild(d, b);
        if (!first) first = d; last = d;
      }
      selectBlocks(first, last);
      afterChange();
      return 'ok';
    },
    undo: function(){
      if (window.__index > 0) { window.__index--; root().innerHTML = window.__history[window.__index]; window.__edits++; return 'ok'; }
      return 'noop';
    },
    redo: function(){
      if (window.__index < window.__history.length - 1) { window.__index++; root().innerHTML = window.__history[window.__index]; window.__edits++; return 'ok'; }
      return 'noop';
    },
    selectAll: function(){
      var e = root(); var nr = document.createRange(); nr.selectNodeContents(e); setSelectionRange(nr);
      return 'ok';
    },
    copyText: function(){
      var t = window.__savedRange ? window.__savedRange.toString() : '';
      if (!t) { var s = sel(); t = s ? s.toString() : ''; }
      return t;
    },
    pasteText: function(text){
      var r = restore(); if (!r) return 'no-selection';
      r.deleteContents();
      var tn = document.createTextNode(text);
      r.insertNode(tn);
      var nr = document.createRange(); nr.setStartAfter(tn); nr.collapse(true);
      setSelectionRange(nr);
      afterChange();
      return 'ok';
    },
    savePayload: function(){
      try {
        var e = root();
        var hs = [];
        e.querySelectorAll('h1,h2').forEach(function(n){ var t = (n.innerText || '').trim(); if (t) hs.push({t: t, l: n.tagName.toLowerCase()}); });
        var text = e.innerText || e.textContent || '';
        AndroidEditor.onSavePayload(JSON.stringify({text: text, html: e.innerHTML, headings: hs}));
        return 'ok';
      } catch (err) {
        AndroidEditor.onSaveError(String(err));
        return 'no-editor';
      }
    }
  };
})();
"""

private fun escapeEditorHtml(text: String): String = text
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")

/** Full-screen host for the TXT editor; declared with adjustResize so the toolbar stays above the IME. */
class TxtEditorActivity : ComponentActivity() {
    private var database: AssistantDatabase? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val assetId = intent.getLongExtra(EXTRA_ASSET_ID, -1L)
        val db = Room.databaseBuilder(applicationContext, AssistantDatabase::class.java, "assistant-assets.db")
            .addMigrations(splitOfficeMigration, sourceFolderMigration, imageLabelsMigration, imageDescriptionMigration, searchableTextMigration, assetChunksMigration, visualDescriptionMigration)
            .build()
        database = db
        val repository = AssetRepository(applicationContext, db.assetDao(), db.semanticDao())
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF535FD2), background = Color(0xFFF7F7FB))) {
                var asset by remember { mutableStateOf<Asset?>(null) }
                var missing by remember { mutableStateOf(false) }
                LaunchedEffect(assetId) {
                    val loaded = withContext(Dispatchers.IO) { runCatching { db.assetDao().get(assetId) }.getOrNull() }
                    if (loaded == null) missing = true else asset = loaded
                }
                val current = asset
                when {
                    current != null -> TxtEditorScreen(
                        asset = current,
                        repository = repository,
                        onClose = { finish() },
                        onSaved = {
                            Toast.makeText(applicationContext, "已保存", Toast.LENGTH_SHORT).show()
                            finish()
                        },
                    )
                    missing -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("找不到这个 TXT 资源", color = Color(0xFF7B392F)) }
                    else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = editorMuted) }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { database?.close() }
    }

    companion object {
        const val EXTRA_ASSET_ID = "assetId"
    }
}
