package com.example.personalassistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

private val editorPaper = Color(0xFFF3F0E5)
private val editorInk = Color(0xFF302D27)
private val editorMuted = Color(0xFF716A5C)
private val editorToolbar = Color(0xFFEDE8D8)
private val editorLine = Color(0xFFD9D3C2)
private val editorSelection = Color(0x334E63E6)

private val editorColors = listOf(
    "默认" to 0xFF302D27.toInt(),
    "红" to 0xFFC62828.toInt(),
    "橙" to 0xFFE65100.toInt(),
    "黄" to 0xFFB58900.toInt(),
    "绿" to 0xFF2E7D32.toInt(),
    "青" to 0xFF00796B.toInt(),
    "蓝" to 0xFF1565C0.toInt(),
    "紫" to 0xFF6A1B9A.toInt(),
    "粉" to 0xFFC2185B.toInt(),
    "棕" to 0xFF6D4C41.toInt(),
    "灰" to 0xFF616161.toInt(),
)

/**
 * TXT editor opened by long-pressing the reading page.
 * Plain text is written back to the original .txt file on 确认; rich formatting
 * (bold / italic / underline / color / font size / alignment / 大目录 / 小目录) lives in a local sidecar.
 *
 * The document is rendered as a Compose [LazyColumn] of paragraphs, so only visible paragraphs are
 * laid out and drawn. (The previous WebView `contenteditable` layout made long novels lag badly while
 * scrolling.) Tapping a paragraph edits that single paragraph in a text field; long-pressing and
 * dragging selects a range across paragraphs for toolbar formatting.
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
    var editor by remember(asset.id) { mutableStateOf<TxtEditorState?>(null) }
    var error by remember(asset.id) { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var editFocusTick by remember { mutableIntStateOf(0) }
    var editTarget by remember { mutableIntStateOf(-1) }

    val state = editor
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    fun handleSavePayload(payloadJson: String) {
        if (!saving) return
        val s = editor
        val payload = runCatching { JSONObject(payloadJson) }.getOrNull()
        if (s == null || payload == null) {
            saving = false
            toast("读取编辑内容失败，请重试")
            return
        }
        val newText = normalizeEditedText(payload.optString("text"), s.originalText)
        val newHtml = payload.optString("html")
        val headings = payload.optJSONArray("headings")
        val textChanged = newText != s.originalText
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
                onSaved(updated)
            } catch (e: Exception) {
                saving = false
                toast(e.message ?: "保存失败")
            }
        }
    }

    fun save() {
        val s = editor ?: return
        if (saving) return
        saving = true
        handleSavePayload(s.payload())
    }

    fun requestClose() {
        if ((editor?.dirty == true) && !saving) confirmDiscard = true else onClose()
    }

    fun enterEdit(blockIndex: Int, offset: Int) {
        val s = editor ?: return
        if (blockIndex !in s.blocks.indices) return
        // Tapping another paragraph while one is being edited: drop the old field's focus first.
        focusManager.clearFocus()
        s.setCaret(DocPos(blockIndex, offset.coerceAtLeast(0)))
        s.syncPendingFromSelection()
        editTarget = blockIndex
        editFocusTick++
    }

    // Once the IME has finished resizing the list, make sure the paragraph being edited is still visible.
    // (Keyed on the edit tick only: reading the IME inset in composition would recompose the whole
    // screen on every animation frame while the keyboard slides in.)
    LaunchedEffect(editFocusTick) {
        val s = editor ?: return@LaunchedEffect
        if (s.mode != EditorMode.EDIT) return@LaunchedEffect
        delay(320)
        val target = s.head.block
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target } ?: return@LaunchedEffect
        val vpTop = listState.layoutInfo.viewportStartOffset
        val vpBottom = listState.layoutInfo.viewportEndOffset
        val delta = when {
            info.offset < vpTop -> info.offset - vpTop
            info.offset + info.size > vpBottom -> info.offset + info.size - vpBottom
            else -> 0
        }
        if (delta != 0) listState.scrollBy(delta.toFloat())
    }

    fun leaveEdit() {
        val s = editor ?: return
        focusManager.clearFocus()
        keyboard?.hide()
        if (s.hasSelection()) s.mode = EditorMode.SELECT else s.clearSelection()
    }

    fun runFormat(action: (TxtEditorState) -> Unit) {
        val s = editor ?: return
        if (!s.hasSelection() && s.mode != EditorMode.EDIT) {
            toast("请先长按选中要调整的文字")
            return
        }
        action(s)
        s.syncPendingFromSelection()
    }

    fun copySelection() {
        val s = editor ?: return
        val text = s.selectedText()
        if (text.isEmpty()) { toast("请先长按选中要复制的文字"); return }
        clipboard.setPrimaryClip(ClipData.newPlainText("文本", text))
        toast("已复制")
    }

    fun pasteClipboard() {
        val s = editor ?: return
        if (s.mode == EditorMode.BROWSE) { toast("请先点一下要粘贴的位置"); return }
        val text = clipboard.primaryClip?.let { clip ->
            if (clip.itemCount > 0) clip.getItemAt(0).coerceToText(context)?.toString() else null
        }.orEmpty()
        if (text.isEmpty()) { toast("剪贴板里没有可粘贴的文字"); return }
        s.replaceSelection(text)
        if (s.mode == EditorMode.EDIT) {
            editTarget = s.head.block
            editFocusTick++
        }
    }

    LaunchedEffect(asset.id) {
        try {
            val loaded = withContext(Dispatchers.IO) { loadTxtEditorContent(context, asset) }
            editor = TxtEditorState(loaded.blocks, loaded.originalText)
        } catch (e: Exception) {
            error = e.message ?: "无法读取这个 TXT 文件"
        }
    }

    BackHandler {
        val s = editor
        when {
            confirmDiscard -> confirmDiscard = false
            saving -> Unit
            s != null && s.mode == EditorMode.EDIT -> leaveEdit()
            s != null && s.mode == EditorMode.SELECT -> s.clearSelection()
            else -> requestClose()
        }
    }

    Surface(Modifier.fillMaxSize(), color = editorPaper) {
        Column(Modifier.fillMaxSize().imePadding().statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { requestClose() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "取消编辑") }
                Column(Modifier.weight(1f)) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, color = editorInk)
                    Text("TXT 编辑 · ${state?.charCount ?: 0} 字", style = MaterialTheme.typography.labelSmall, color = editorMuted)
                }
                TextButton(onClick = { save() }, enabled = state != null && error == null && !saving) {
                    Text(if (saving) "保存中…" else "确认", fontWeight = FontWeight.SemiBold)
                }
            }
            HorizontalDivider(color = editorLine)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    error != null -> Text(error.orEmpty(), Modifier.align(Alignment.Center).padding(24.dp), color = Color(0xFF7B392F))
                    state == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = editorMuted)
                    else -> TxtEditorDocument(
                        state = state,
                        listState = listState,
                        editFocusTick = editFocusTick,
                        editTarget = editTarget,
                        onTapParagraph = { block, offset -> enterEdit(block, offset) },
                        onSelectionStarted = { focusManager.clearFocus() },
                        onBlockTapDuringEdit = { focusManager.clearFocus() },
                    )
                }
            }
            if (state != null && error == null) {
                HorizontalDivider(color = editorLine)
                TxtEditorToolbar(
                    state = state,
                    onUndo = { state.undo(); state.syncPendingFromSelection() },
                    onRedo = { state.redo(); state.syncPendingFromSelection() },
                    onCopy = { copySelection() },
                    onPaste = { pasteClipboard() },
                    onSelectAll = { state.setSelection(DocPos(0, 0), DocPos(state.blocks.lastIndex, state.blocks.lastOrNull()?.plain?.length ?: 0)); state.syncPendingFromSelection(); focusManager.clearFocus() },
                    onCursor = {
                        // "光标"：enter edit mode at the current caret / selection start.
                        val pos = state.selectionStart()
                        enterEdit(pos.block.coerceIn(0, state.blocks.lastIndex), pos.offset)
                    },
                    onDelete = {
                        when {
                            state.hasSelection() -> { state.replaceSelection(""); state.clearSelection() }
                            state.mode == EditorMode.EDIT -> {
                                if (state.deleteBackward() != null) {
                                    editTarget = state.head.block
                                    editFocusTick++
                                }
                            }
                            else -> toast("请先长按选中要删除的文字")
                        }
                    },
                    onFormat = { action -> runFormat(action) },
                    onBlockKind = { kind -> runFormat { it.setBlockKind(kind) } },
                    onAlign = { side -> runFormat { it.setAlign(side) } },
                )
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("放弃修改？") },
            text = { Text("当前修改还没有保存，返回后会丢失。") },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; onClose() }) {
                    Text("放弃修改", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("继续编辑") } },
        )
    }
}

// ==================================================================== document list

private const val BLOCK_TEXT_INSET_DP = 20
private const val BLOCK_VERTICAL_INSET_DP = 2

@Composable
private fun TxtEditorDocument(
    state: TxtEditorState,
    listState: LazyListState,
    editFocusTick: Int,
    editTarget: Int,
    onTapParagraph: (block: Int, offset: Int) -> Unit,
    onSelectionStarted: () -> Unit,
    onBlockTapDuringEdit: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val blocks = state.blocks
    // Read directly so the layout reflects undo / structural edits immediately; this only re-runs the
    // whole list lambda when paragraphs are inserted or removed, not when typing or formatting.
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 48.dp),
        ) {
            items(count = blocks.size, key = { it }, contentType = { "txt-block" }) { index ->
                val block = blocks.getOrNull(index) ?: return@items
                val isEditing = state.mode == EditorMode.EDIT && state.head.block == index
                val selRange: IntRange? = if (state.mode == EditorMode.SELECT && state.hasSelection()) {
                    val s = state.selectionStart(); val e = state.selectionEnd()
                    val from = if (index < s.block) -1 else if (index == s.block) s.offset else 0
                    val to = if (index > e.block) -1 else if (index == e.block) e.offset else block.plain.length
                    if (from < 0 || to < 0) null else from..to
                } else null
                TxtBlockRow(
                    state = state,
                    index = index,
                    block = block,
                    isEditing = isEditing,
                    selRange = selRange,
                    editFocusTick = if (editTarget == index) editFocusTick else 0,
                    onTap = { offset ->
                        // A tap while another paragraph is being edited sets the caret here after committing focus.
                        onTapParagraph(index, offset)
                    },
                    onLongPress = { offset ->
                        onSelectionStarted()
                        state.startSelection(DocPos(index, offset))
                    },
                    onDrag = { pos, off ->
                        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                        if (info == null) {
                            state.dragSelectionTo(DocPos(index, off))
                        } else {
                            val viewportY = info.offset + pos.y
                            val target = listState.layoutInfo.visibleItemsInfo.firstOrNull { viewportY >= it.offset && viewportY < it.offset + it.size }
                            if (target == null || target.index == index) {
                                state.dragSelectionTo(DocPos(index, off))
                            } else {
                                // Dragging past the edge of the starting paragraph selects whole paragraphs in between.
                                val atEnd = viewportY >= info.offset + info.size
                                val len = state.blocks.getOrNull(target.index)?.plain?.length ?: 0
                                state.dragSelectionTo(DocPos(target.index, if (atEnd) len else 0))
                            }
                        }
                    },
                    onEditCaret = { offset ->
                        if (state.mode == EditorMode.EDIT && state.head.block == index) {
                            state.setCaret(DocPos(index, offset))
                            state.syncPendingFromSelection()
                        }
                    },
                )
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TxtBlockRow(
    state: TxtEditorState,
    index: Int,
    block: TxtBlock,
    isEditing: Boolean,
    selRange: IntRange?,
    editFocusTick: Int,
    onTap: (offset: Int) -> Unit,
    onLongPress: (offset: Int) -> Unit,
    onDrag: (position: Offset, offset: Int) -> Unit,
    onEditCaret: (offset: Int) -> Unit,
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val naturalPx = TxtEditorModel.naturalSize(block.kind)
    val lineHeightSp = (naturalPx * 1.85f).sp
    val baseStyle = TextStyle(
        color = editorInk,
        fontSize = naturalPx.sp,
        lineHeight = lineHeightSp,
        fontWeight = if (block.isHeading) FontWeight.Bold else FontWeight.Normal,
    )
    val align = when (block.align) {
        "center" -> TextAlign.Center
        "right" -> TextAlign.End
        else -> TextAlign.Start
    }
    val plain = block.plain
    val annotated = remember(block.version, block.kind, block.spans, selRange, isEditing) {
        paragraphAnnotated(block, selRange, isEditing)
    }
    var layoutResult by remember(index) { mutableStateOf<TextLayoutResult?>(null) }
    val insetPx = with(density) { BLOCK_TEXT_INSET_DP.dp.toPx() }
    val vInsetPx = with(density) { BLOCK_VERTICAL_INSET_DP.dp.toPx() }

    fun offsetAt(position: Offset): Int {
        val layout = layoutResult ?: return 0
        if (plain.isEmpty()) return 0
        val x = position.x - insetPx
        val y = position.y - vInsetPx
        val clamped = Offset(x.coerceIn(0f, layout.size.width.toFloat().coerceAtLeast(1f)), y.coerceIn(0f, layout.size.height.toFloat()))
        return layout.getOffsetForPosition(clamped).coerceIn(0, plain.length)
    }

    if (isEditing) {
        val focusRequester = remember(index) { FocusRequester() }
        val bringRequester = remember(index) { BringIntoViewRequester() }
        val initialCaret = state.head.offset.coerceIn(0, plain.length)
        // Keyed by paragraph index only: the field keeps its own value (including IME composition) while typing,
        // and external edits (undo/redo, toolbar) resync it through [block.version].
        var value by remember(index) {
            mutableStateOf(TextFieldValue(plain, androidx.compose.ui.text.TextRange(initialCaret, initialCaret)))
        }
        // External change to this paragraph (undo/redo, delete, paste ...): resync the field text.
        LaunchedEffect(block.version) {
            val expected = state.blocks.getOrNull(index)?.plain ?: ""
            if (value.text != expected) {
                val c = state.head.offset.coerceIn(0, expected.length)
                value = TextFieldValue(expected, androidx.compose.ui.text.TextRange(c, c))
            }
        }
        LaunchedEffect(editFocusTick) {
            if (editFocusTick > 0) {
                runCatching { focusRequester.requestFocus() }
                // Keep the paragraph on screen after the IME shrinks the list (one-shot, no per-frame scrolling).
                delay(60)
                runCatching { bringRequester.bringIntoView() }
            }
        }
        BasicTextField(
            value = value,
            onValueChange = { newValue ->
                val old = value
                val oldText = old.text
                val newText = newValue.text
                val newCaret = newValue.selection.start
                if (newText != oldText) {
                    val oldS = minOf(old.selection.start, old.selection.end)
                    val oldE = maxOf(old.selection.start, old.selection.end)
                    val newLen = newText.length
                    val oldLen = oldText.length
                    if (oldS != oldE) {
                        // The field replaced the selected text with whatever was typed.
                        val prefix = oldText.substring(0, oldS)
                        val suffix = oldText.substring(oldE)
                        val typed = newText.removePrefix(prefix).removeSuffix(suffix)
                        // Route through the model so styling and multi-line paste are handled consistently.
                        state.setSelection(DocPos(index, oldS), DocPos(index, oldE))
                        state.replaceSelection(typed)
                        value = newValue
                        return@BasicTextField
                    }
                    if (newLen == oldLen - 1) {
                        val p = commonPrefix(oldText, newText)
                        if (p == 0 && newCaret == 0) {
                            // Backspace at the very start of the paragraph: merge into the previous one.
                            if (state.deleteBackward() != null) {
                                value = TextFieldValue(newText, androidx.compose.ui.text.TextRange(0, 0))
                            } else value = newValue
                            return@BasicTextField
                        }
                        if (newCaret == oldS && p == oldS - 1) {
                            // Backspace: delete the character before the caret.
                            state.setCaret(DocPos(index, oldS - 1))
                            state.setSelection(DocPos(index, oldS - 1), DocPos(index, oldS))
                            state.replaceSelection("")
                        } else {
                            // Forward delete (or unknown): delete the character at the new caret.
                            state.setSelection(DocPos(index, p), DocPos(index, p + 1))
                            state.replaceSelection("")
                        }
                        value = newValue
                        return@BasicTextField
                    }
                    if (newLen == oldLen + 1) {
                        val p = commonPrefix(oldText, newText)
                        val inserted = newText.substring(p, p + 1)
                        // A newline from a hardware keyboard / Enter: split the paragraph like the old editor did.
                        state.setCaret(DocPos(index, p))
                        state.replaceSelection(inserted)
                        value = newValue
                        return@BasicTextField
                    }
                    // Multi-character change (IME commit, paste, autocorrect): replace the differing span.
                    val p = commonPrefix(oldText, newText)
                    val suffix = commonSuffix(oldText, newText, p)
                    val removedEnd = oldLen - suffix
                    val inserted = newText.substring(p, newLen - suffix)
                    state.setSelection(DocPos(index, p), DocPos(index, removedEnd))
                    state.replaceSelection(inserted)
                    value = newValue
                    return@BasicTextField
                }
                value = newValue
                if (newValue.selection.collapsed) onEditCaret(newCaret)
            },
            textStyle = baseStyle.copy(textAlign = align, color = editorInk),
            cursorBrush = SolidColor(editorInk),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .bringIntoViewRequester(bringRequester)
                .padding(horizontal = BLOCK_TEXT_INSET_DP.dp, vertical = BLOCK_VERTICAL_INSET_DP.dp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Default),
            onTextLayout = { r -> layoutResult = r },
        )
    } else {
        Box(
            Modifier
                .fillMaxWidth()
                .blockGestures(
                    onTap = { pos -> onTap(offsetAt(pos)) },
                    onLongPress = { pos ->
                        val off = offsetAt(pos)
                        // A short haptic tick tells the user the selection started.
                        runCatching { (context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator)?.vibrate(android.os.VibrationEffect.createOneShot(12, 60)) }
                        onLongPress(off)
                    },
                    onDrag = { pos -> onDrag(pos, offsetAt(pos)) },
                )
                .padding(horizontal = BLOCK_TEXT_INSET_DP.dp, vertical = BLOCK_VERTICAL_INSET_DP.dp)
        ) {
            if (plain.isEmpty()) {
                // Empty paragraph keeps the line height and stays tappable.
                Text(
                    text = "\u200B",
                    style = baseStyle.copy(textAlign = align),
                    onTextLayout = { r -> layoutResult = r },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(
                    text = annotated,
                    style = baseStyle.copy(textAlign = align),
                    onTextLayout = { r -> layoutResult = r },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Tap = short press without movement; long press = hold without movement; drag after the long press
 * reports positions so the selection can be extended. While a finger moves before the long-press
 * timeout, the gesture is left to the parent list so scrolling stays native.
 */
private fun Modifier.blockGestures(
    onTap: (Offset) -> Unit,
    onLongPress: (Offset) -> Unit,
    onDrag: (Offset) -> Unit,
): Modifier = this.then(
    Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val downPos = down.position
            val slop = viewConfiguration.touchSlop
            var tapPos: Offset? = null
            var moved = false
            // Watch the pointer until it lifts, moves past touch slop (a scroll for the parent list),
            // or the long-press timeout elapses. Unlike awaitLongPressOrCancellation this also reports
            // the lift position, so a quick tap still reaches onTap.
            withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        if ((change.position - downPos).getDistance() <= slop) tapPos = change.position
                        break
                    }
                    if ((change.position - downPos).getDistance() > slop || change.isConsumed) {
                        moved = true
                        break
                    }
                }
            }
            val tap = tapPos
            if (tap != null) {
                onTap(tap)
            } else if (!moved) {
                // Held still for the long-press timeout: start a selection and follow the drag.
                onLongPress(downPos)
                drag(down.id) { change ->
                    onDrag(change.position)
                    change.consume()
                }
            }
        }
    }
)

/** Builds the annotated string for a paragraph: inline styles plus the selection highlight. */
private fun paragraphAnnotated(block: TxtBlock, selRange: IntRange?, isEditing: Boolean): AnnotatedString {
    val plain = block.plain
    val glyphs = TxtEditorModel.glyphs(block)
    return buildAnnotatedString {
        append(plain)
        var i = 0
        val n = glyphs.size
        while (i < n) {
            var j = i + 1
            while (j < n && sameGlyph(glyphs[i], glyphs[j])) j++
            val g = glyphs[i]
            addStyle(
                SpanStyle(
                    color = if (g.colorArgb != null) Color(g.colorArgb) else editorInk,
                    fontSize = g.sizePx.sp,
                    fontWeight = if (g.bold) FontWeight.Bold else FontWeight.Normal,
                    fontStyle = if (g.italic) FontStyle.Italic else FontStyle.Normal,
                    textDecoration = if (g.underline) TextDecoration.Underline else null,
                ),
                i, j,
            )
            i = j
        }
        if (!isEditing && selRange != null && !selRange.isEmpty()) {
            addStyle(SpanStyle(background = editorSelection), selRange.first.coerceIn(0, plain.length), (selRange.last + 1).coerceIn(0, plain.length))
        }
    }
}

private fun commonPrefix(a: String, b: String): Int {
    val n = minOf(a.length, b.length); var i = 0
    while (i < n && a[i] == b[i]) i++
    return i
}

private fun commonSuffix(a: String, b: String, prefix: Int): Int {
    val max = minOf(a.length, b.length) - prefix; var i = 0
    while (i < max && a[a.length - 1 - i] == b[b.length - 1 - i]) i++
    return i
}

private fun sameGlyph(a: TxtGlyph, b: TxtGlyph): Boolean =
    a.bold == b.bold && a.italic == b.italic && a.underline == b.underline && a.colorArgb == b.colorArgb && a.sizePx == b.sizePx

// ==================================================================== toolbar

@Composable
private fun TxtEditorToolbar(
    state: TxtEditorState,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onSelectAll: () -> Unit,
    onCursor: () -> Unit,
    onDelete: () -> Unit,
    onFormat: ((TxtEditorState) -> Unit) -> Unit,
    onBlockKind: (String) -> Unit,
    onAlign: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(editorToolbar).padding(horizontal = 8.dp, vertical = 6.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EditorToolButton("B", bold = true, active = state.pendingBold) { onFormat { it.toggleBold() } }
            EditorToolButton("I", italic = true, active = state.pendingItalic) { onFormat { it.toggleItalic() } }
            EditorToolButton("U", underline = true, active = state.pendingUnderline) { onFormat { it.toggleUnderline() } }
            EditorToolButton("A−") {
                val cur = state.pendingSizePx ?: TxtEditorModel.naturalSize(state.blocks.getOrNull(state.head.block)?.kind ?: TxtEditorModel.KIND_BODY)
                val idx = TxtEditorModel.FONT_SIZES.indexOfFirst { it >= cur }.let { if (it < 0) TxtEditorModel.FONT_SIZES.lastIndex else it }
                val next = TxtEditorModel.FONT_SIZES[(idx - 1).coerceAtLeast(0)]
                onFormat { it.setSize(next) }
            }
            Text(sizeLabel(state.pendingSizePx ?: TxtEditorModel.naturalSize(state.blocks.getOrNull(state.head.block)?.kind ?: TxtEditorModel.KIND_BODY)), style = MaterialTheme.typography.labelSmall, color = editorMuted)
            EditorToolButton("A+") {
                val cur = state.pendingSizePx ?: TxtEditorModel.naturalSize(state.blocks.getOrNull(state.head.block)?.kind ?: TxtEditorModel.KIND_BODY)
                val idx = TxtEditorModel.FONT_SIZES.indexOfLast { it <= cur }.let { if (it < 0) 0 else it }
                val next = TxtEditorModel.FONT_SIZES[(idx + 1).coerceAtMost(TxtEditorModel.FONT_SIZES.lastIndex)]
                onFormat { it.setSize(next) }
            }
            EditorToolButton("清除格式") { onFormat { it.clearFormat() } }
            EditorToolButton("正文") { onBlockKind(TxtEditorModel.KIND_BODY) }
            EditorToolButton("大目录") { onBlockKind(TxtEditorModel.KIND_H1) }
            EditorToolButton("小目录") { onBlockKind(TxtEditorModel.KIND_H2) }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EditorToolButton("左对齐") { onAlign("left") }
            EditorToolButton("居中") { onAlign("center") }
            EditorToolButton("右对齐") { onAlign("right") }
            EditorToolButton("撤销", enabled = state.canUndo, onClick = onUndo)
            EditorToolButton("重做", enabled = state.canRedo, onClick = onRedo)
            EditorToolButton("复制", onClick = onCopy)
            EditorToolButton("粘贴", onClick = onPaste)
            EditorToolButton("全选", onClick = onSelectAll)
            EditorToolButton("光标", onClick = onCursor)
            EditorToolButton("删除", onClick = onDelete)
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("文字颜色", style = MaterialTheme.typography.labelSmall, color = editorMuted)
            editorColors.forEach { (name, argb) ->
                val active = if (name == "默认") state.pendingColor == null || state.pendingColor == argb else state.pendingColor == argb
                EditorColorDot(name, argb, active) {
                    onFormat { it.setColor(if (name == "默认") null else argb) }
                }
            }
        }
    }
}

private fun sizeLabel(px: Int?): String {
    val p = px ?: TxtEditorModel.SIZE_BODY_PX
    return when {
        p < TxtEditorModel.SIZE_BODY_PX -> "小"
        p == TxtEditorModel.SIZE_BODY_PX -> "中"
        p == TxtEditorModel.SIZE_H2_PX -> "大"
        p == TxtEditorModel.SIZE_H1_PX -> "特大"
        else -> "${p}px"
    }
}

@Composable
private fun EditorColorDot(name: String, argb: Int, active: Boolean, onClick: () -> Unit) {
    val color = Color(argb)
    Box(
        Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(color)
            .then(if (active) Modifier.border(2.dp, editorInk, CircleShape) else Modifier)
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
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        modifier = Modifier.heightIn(min = 34.dp),
        shape = RoundedCornerShape(8.dp),
        colors = if (active) ButtonDefaults.outlinedButtonColors(containerColor = Color(0x22535FD2)) else ButtonDefaults.outlinedButtonColors(),
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (bold || active) FontWeight.Bold else FontWeight.Medium,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
            textDecoration = if (underline) TextDecoration.Underline else null,
        )
    }
}

// ==================================================================== file helpers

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

private class LoadedEditor(val originalText: String, val blocks: List<TxtBlock>)

private fun loadTxtEditorContent(context: Context, asset: Asset): LoadedEditor {
    val uri = Uri.parse(asset.uri)
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: throw IOException("无法读取这个 TXT 文件，请检查文件权限")
    val text = decodeTxtBytes(bytes).replace("\r\n", "\n").replace('\r', '\n')
    val saved = runCatching {
        val file = sidecarFile(context, asset.id)
        if (file.exists()) JSONObject(file.readText(Charsets.UTF_8)) else null
    }.getOrNull()
    val blocks = if (saved != null && saved.optString("hash") == textHash(text) && saved.optString("html").isNotBlank()) {
        TxtEditorModel.blocksFromSidecar(saved.getString("html"), text)
    } else {
        TxtEditorModel.blocksFromText(text)
    }
    return LoadedEditor(text, blocks)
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
        val result = runCatching { strict.decode(ByteBuffer.wrap(sample), CharBuffer.allocate(sampleSize + 4), sampleSize < bytes.size) }.getOrNull()
        if (result != null && !result.isError) Charsets.UTF_8 else Charset.forName("GB18030")
    }
    return String(bytes, charset)
}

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
