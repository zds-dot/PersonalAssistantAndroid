package com.example.personalassistant

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** One position in the document: paragraph index plus character offset inside that paragraph. */
internal data class DocPos(val block: Int, val offset: Int) : Comparable<DocPos> {
    override fun compareTo(other: DocPos): Int = if (block != other.block) block.compareTo(other.block) else offset.compareTo(other.offset)
}

/** Style applied to the next selection, or to text typed at the caret (word-processor sticky style). */
internal data class StyleSpec(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val colorArgb: Int? = null,
    /** Absolute px size; null means "inherit the paragraph default". */
    val sizePx: Int? = null,
)

internal enum class EditorMode { BROWSE, SELECT, EDIT }

/**
 * Editor state for the virtualized TXT editor.
 *
 * The document is a plain list of paragraphs ([TxtBlock]). Formatting rewrites only the selected
 * spans, a paragraph is only re-rendered when its `version` changes, and typing happens in a
 * single-paragraph text field, so work is proportional to what is on screen instead of the size
 * of the whole novel (which is what made the old WebView editor lag on long books).
 */
internal class TxtEditorState(initial: List<TxtBlock>, val originalText: String) {
    var blocks by mutableStateOf(initial)
        private set

    var mode by mutableStateOf(EditorMode.BROWSE)
    var dirty by mutableStateOf(false)
        private set
    var charCount by mutableIntStateOf(0)
        private set

    /** Bumped when paragraphs are inserted or removed, so the lazy list re-reads [blocks]. */
    var structureVersion by mutableIntStateOf(0)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    // ---- selection (SELECT mode) or caret (EDIT mode)
    var anchor by mutableStateOf(DocPos(0, 0))
        private set
    var head by mutableStateOf(DocPos(0, 0))
        private set

    // ---- pending (sticky) inline style for the caret / newly typed text
    var pendingBold by mutableStateOf(false)
        private set
    var pendingItalic by mutableStateOf(false)
        private set
    var pendingUnderline by mutableStateOf(false)
        private set
    var pendingColor by mutableStateOf<Int?>(null)
        private set
    var pendingSizePx by mutableStateOf<Int?>(null)
        private set

    private val maxHistory = 60
    private val undoStack = ArrayDeque<List<TxtBlock>>()
    private val redoStack = ArrayDeque<List<TxtBlock>>()

    init { recount() }

    /** Characters that would be typed: every non-empty paragraph plus the newlines separating them. */
    private fun recount() {
        var n = 0
        for (i in blocks.indices) {
            // Avoid materializing each paragraph's concatenated `plain` string just to count it.
            // This runs after edits too, where rebuilding strings for the whole novel can stall IME input.
            n += blocks[i].textLength()
            if (i > 0) n += 1
        }
        charCount = n
    }

    fun selectionStart(): DocPos = if (anchor <= head) anchor else head
    fun selectionEnd(): DocPos = if (anchor <= head) head else anchor
    fun hasSelection(): Boolean = anchor != head
    fun caret(): DocPos = head

    fun clearSelection() { mode = EditorMode.BROWSE }

    fun setSelection(a: DocPos, b: DocPos) {
        anchor = a; head = b; mode = EditorMode.SELECT
    }

    /** Long-press: start a selection anchored at [pos]. */
    fun startSelection(pos: DocPos) {
        anchor = pos; head = pos; mode = EditorMode.SELECT
    }

    /** Drag: move the free end of the selection, keeping the anchor fixed. */
    fun dragSelectionTo(pos: DocPos) {
        if (mode != EditorMode.SELECT) return
        head = pos
    }

    fun setCaret(pos: DocPos) {
        anchor = pos; head = pos; mode = EditorMode.EDIT
    }

    /** Keep the platform text field active while exposing its native selection to formatting tools. */
    fun setEditingSelection(start: DocPos, end: DocPos) {
        anchor = start; head = end; mode = EditorMode.EDIT
    }

    private fun pushUndo() {
        undoStack.addLast(blocks)
        if (undoStack.size > maxHistory) undoStack.removeFirst()
        redoStack.clear()
        canUndo = undoStack.isNotEmpty(); canRedo = false
    }

    /** Applies a non-structural change (same paragraph count): only touched paragraphs get a new version. */
    private fun commitSameShape(newBlocks: List<TxtBlock>, recordUndo: Boolean = true) {
        if (recordUndo) pushUndo()
        val sameSize = newBlocks.size == blocks.size
        if (sameSize) {
            // Update the cached count from changed paragraphs only. The list copy remains O(paragraphs),
            // but this avoids scanning and concatenating all text on every keystroke or format change.
            var delta = 0
            for (i in blocks.indices) {
                val before = blocks[i]
                val after = newBlocks[i]
                if (before !== after) delta += after.textLength() - before.textLength()
            }
            charCount += delta
        }
        blocks = newBlocks
        dirty = true
        if (!sameSize) recount()
    }

    private fun commitStructural(newBlocks: List<TxtBlock>, recordUndo: Boolean = true) {
        if (recordUndo) pushUndo()
        blocks = newBlocks
        dirty = true
        structureVersion++
        recount()
    }

    private fun clampCaret() {
        if (blocks.isEmpty()) { anchor = DocPos(0, 0); head = DocPos(0, 0); return }
        fun clamp(p: DocPos): DocPos {
            val bi = p.block.coerceIn(0, blocks.lastIndex)
            return DocPos(bi, p.offset.coerceIn(0, blocks[bi].plain.length))
        }
        anchor = clamp(anchor); head = clamp(head)
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        redoStack.addLast(blocks)
        blocks = undoStack.removeLast()
        canUndo = undoStack.isNotEmpty(); canRedo = true
        structureVersion++
        dirty = true
        recount()
        clearSelection()
        clampCaret()
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.addLast(blocks)
        blocks = redoStack.removeLast()
        canUndo = true; canRedo = redoStack.isNotEmpty()
        structureVersion++
        dirty = true
        recount()
        clearSelection()
        clampCaret()
    }

    // ============================================================ reading helpers

    /** Plain text of the current selection (paragraphs joined with newlines). */
    fun selectedText(): String {
        val s = selectionStart(); val e = selectionEnd()
        if (s == e) return ""
        if (s.block == e.block) {
            val t = blocks.getOrNull(s.block)?.plain ?: return ""
            return t.substring(s.offset.coerceIn(0, t.length), e.offset.coerceIn(0, t.length))
        }
        val sb = StringBuilder()
        for (k in s.block..minOf(e.block, blocks.lastIndex)) {
            val t = blocks[k].plain
            when (k) {
                s.block -> sb.append(t.substring(s.offset.coerceIn(0, t.length)))
                e.block -> { sb.append('\n'); sb.append(t.substring(0, e.offset.coerceIn(0, t.length))) }
                else -> { sb.append('\n'); sb.append(t) }
            }
        }
        return sb.toString()
    }

    fun styleOf(pos: DocPos): StyleSpec {
        val b = blocks.getOrNull(pos.block) ?: return StyleSpec()
        if (b.newline || b.plain.isEmpty()) return StyleSpec(bold = b.isHeading)
        val text = b.plain
        var probe = pos.offset.coerceIn(0, text.length)
        if (probe >= text.length) probe = text.length - 1
        val natural = TxtEditorModel.naturalSize(b.kind)
        for (sp in b.spans) {
            if (probe >= sp.start && probe < sp.end) {
                val size = if (sp.sizePx > 0) sp.sizePx else natural
                return StyleSpec(
                    bold = sp.bold || b.isHeading,
                    italic = sp.italic,
                    underline = sp.underline,
                    colorArgb = sp.colorArgb,
                    sizePx = if (size == natural) null else size,
                )
            }
        }
        return StyleSpec(bold = b.isHeading)
    }

    fun selectionStyle(): StyleSpec = styleOf(selectionStart())

    fun pending(): StyleSpec = StyleSpec(pendingBold, pendingItalic, pendingUnderline, pendingColor, pendingSizePx)

    private fun setPending(spec: StyleSpec) {
        pendingBold = spec.bold; pendingItalic = spec.italic; pendingUnderline = spec.underline
        pendingColor = spec.colorArgb; pendingSizePx = spec.sizePx
    }

    fun syncPendingFromSelection() = setPending(selectionStyle())
    fun clearPending() = setPending(StyleSpec())

    /** Caret inline toggles for 字号: set the pending size, clearing it when it equals the natural size. */
    fun setPendingSize(px: Int) {
        val b = blocks.getOrNull(head.block)
        val natural = if (b != null) TxtEditorModel.naturalSize(b.kind) else TxtEditorModel.SIZE_BODY_PX
        pendingSizePx = if (px == natural) null else px
    }

    // ============================================================ span maths

    private fun sameStyle(a: TxtSpan, b: TxtSpan): Boolean =
        a.bold == b.bold && a.italic == b.italic && a.underline == b.underline && a.colorArgb == b.colorArgb && a.sizePx == b.sizePx

    private fun normalize(spans: List<TxtSpan>): List<TxtSpan> {
        val out = ArrayList<TxtSpan>(spans.size)
        for (sp in spans.sortedBy { it.start }) {
            if (sp.end <= sp.start && sp.text.isEmpty()) continue
            val last = out.lastOrNull()
            if (last != null && last.end == sp.start && sameStyle(last, sp)) out[out.size - 1] = last.copy(end = sp.end, text = last.text + sp.text)
            else out.add(sp)
        }
        return out
    }

    /** Splits a paragraph's spans around [from]..[to] and maps the overlapping part through [transform]. */
    private fun mapRange(b: TxtBlock, from: Int, to: Int, transform: (TxtSpan, TxtBlock) -> TxtSpan): List<TxtSpan> {
        val out = ArrayList<TxtSpan>(b.spans.size + 4)
        for (sp in b.spans) {
            if (sp.end <= from || sp.start >= to) { out.add(sp); continue }
            if (sp.start < from) {
                val cut = from - sp.start
                out.add(sp.copy(end = from, text = sp.text.substring(0, cut)))
            }
            val ms = maxOf(sp.start, from); val me = minOf(sp.end, to)
            val inner = sp.copy(start = ms, end = me, text = sp.text.substring(ms - sp.start, me - sp.start))
            val mapped = transform(inner, b)
            out.add(mapped.copy(start = ms, end = me, text = inner.text))
            if (sp.end > to) {
                val cut = to - sp.start
                out.add(sp.copy(start = to, text = sp.text.substring(cut)))
            }
        }
        return normalize(out)
    }

    private fun cutSpans(spans: List<TxtSpan>, from: Int, to: Int, shift: Int = 0): List<TxtSpan> {
        val out = ArrayList<TxtSpan>()
        for (sp in spans) {
            val a = maxOf(sp.start, from); val z = minOf(sp.end, to)
            if (z > a) out.add(sp.copy(start = a - shift, end = z - shift, text = sp.text.substring(a - sp.start, z - sp.start)))
        }
        return normalize(out)
    }

    /** Deletes [from, to) and shifts the remaining spans left; characters outside keep their style. */
    private fun removeRange(spans: List<TxtSpan>, from: Int, to: Int): List<TxtSpan> {
        if (to <= from) return spans
        val delta = to - from
        val out = ArrayList<TxtSpan>(spans.size + 2)
        for (sp in spans) {
            if (sp.end <= from) { out.add(sp); continue }
            if (sp.start >= to) { out.add(sp.copy(start = sp.start - delta, end = sp.end - delta)); continue }
            if (sp.start < from) {
                val cut = from - sp.start
                out.add(sp.copy(end = from, text = sp.text.substring(0, cut)))
            }
            if (sp.end > to) {
                val keepFrom = to - sp.start
                out.add(sp.copy(start = from, end = sp.end - delta, text = sp.text.substring(keepFrom)))
            }
        }
        return normalize(out)
    }

    /** Inserts [inserted] at [pos] with the style of [style]; text already there keeps its style. */
    private fun insertRun(spans: List<TxtSpan>, pos: Int, inserted: String, style: TxtSpan): List<TxtSpan> {
        if (inserted.isEmpty()) return spans
        val len = inserted.length
        val out = ArrayList<TxtSpan>(spans.size + 3)
        var placed = false
        val ins = style.copy(start = pos, end = pos + len, text = inserted)
        for (sp in spans) {
            if (sp.end <= pos) { out.add(sp); continue }
            if (sp.start >= pos) {
                if (!placed) { out.add(ins); placed = true }
                out.add(sp.copy(start = sp.start + len, end = sp.end + len)); continue
            }
            val cut = pos - sp.start
            out.add(sp.copy(end = pos, text = sp.text.substring(0, cut)))
            if (!placed) { out.add(ins); placed = true }
            out.add(sp.copy(start = pos + len, end = sp.end + len, text = sp.text.substring(cut)))
        }
        if (!placed) out.add(ins)
        return normalize(out)
    }

    /** True when every selected character satisfies [prop]. */
    private fun allSelected(prop: (TxtSpan, TxtBlock) -> Boolean): Boolean {
        val s = selectionStart(); val e = selectionEnd()
        var any = false
        for (k in s.block..e.block) {
            val b = blocks.getOrNull(k) ?: continue
            if (b.newline) continue
            val from = if (k == s.block) s.offset else 0
            val to = if (k == e.block) e.offset else b.plain.length
            if (to <= from) continue
            for (sp in b.spans) {
                if (sp.end <= from || sp.start >= to) continue
                any = true
                if (!prop(sp, b)) return false
            }
        }
        return any
    }

    // ============================================================ formatting

    private fun mapSelection(transform: (TxtSpan, TxtBlock) -> TxtSpan): Boolean {
        val s = selectionStart(); val e = selectionEnd()
        if (s == e) return false
        val list = blocks.toMutableList()
        for (k in s.block..e.block) {
            val b = blocks.getOrNull(k) ?: continue
            if (b.newline) continue
            val from = if (k == s.block) s.offset else 0
            val to = if (k == e.block) e.offset else b.plain.length
            if (to <= from) continue
            list[k] = b.copy(spans = mapRange(b, from, to, transform), version = b.version + 1)
        }
        commitSameShape(list)
        return true
    }

    private fun toggleInline(prop: (TxtSpan) -> Boolean, set: (TxtSpan, Boolean) -> TxtSpan, flipPending: () -> Unit) {
        if (!hasSelection()) { flipPending(); return }
        val on = allSelected { sp, _ -> prop(sp) }
        mapSelection { sp, _ -> set(sp, !on) }
        syncPendingFromSelection()
    }

    fun toggleBold() = toggleInline({ it.bold }, { sp, on -> sp.copy(bold = on) }, { pendingBold = !pendingBold })
    fun toggleItalic() = toggleInline({ it.italic }, { sp, on -> sp.copy(italic = on) }, { pendingItalic = !pendingItalic })
    fun toggleUnderline() = toggleInline({ it.underline }, { sp, on -> sp.copy(underline = on) }, { pendingUnderline = !pendingUnderline })

    fun setColor(argb: Int?) {
        if (!hasSelection()) { pendingColor = argb; return }
        mapSelection { sp, _ -> sp.copy(colorArgb = argb) }
        syncPendingFromSelection()
    }

    fun setSize(px: Int) {
        if (!hasSelection()) { pendingSizePx = px; return }
        mapSelection { sp, _ -> sp.copy(sizePx = px) }
        syncPendingFromSelection()
    }

    /** Paragraph kind (body / 大目录 / 小目录) for the selection (or the caret's paragraph). */
    fun setBlockKind(kind: String) {
        val s = selectionStart(); val e = selectionEnd()
        val list = blocks.toMutableList()
        var changed = false
        for (k in s.block..e.block) {
            val b = blocks.getOrNull(k) ?: continue
            if (b.newline) {
                if (b.kind != kind) { list[k] = b.copy(kind = kind, version = b.version + 1); changed = true }
                continue
            }
            if (b.kind == kind) continue
            val oldNatural = TxtEditorModel.naturalSize(b.kind)
            // An explicit size equal to the old paragraph default follows the new default.
            val spans = b.spans.map { if (it.sizePx == oldNatural) it.copy(sizePx = 0) else it }
            list[k] = b.copy(kind = kind, spans = spans, version = b.version + 1); changed = true
        }
        if (changed) commitSameShape(list)
        setPending(selectionStyle())
    }

    fun setAlign(side: String) {
        val s = selectionStart(); val e = selectionEnd()
        val list = blocks.toMutableList()
        var changed = false
        for (k in s.block..e.block) {
            val b = blocks.getOrNull(k) ?: continue
            if (b.align != side) { list[k] = b.copy(align = side, version = b.version + 1); changed = true }
        }
        if (changed) commitSameShape(list)
    }

    fun clearFormat() {
        if (!hasSelection()) { clearPending(); return }
        val s = selectionStart(); val e = selectionEnd()
        val list = blocks.toMutableList()
        for (k in s.block..e.block) {
            val b = blocks.getOrNull(k) ?: continue
            if (b.newline) continue
            val from = if (k == s.block) s.offset else 0
            val to = if (k == e.block) e.offset else b.plain.length
            if (to <= from) continue
            val spans = mapRange(b, from, to) { sp, _ -> sp.copy(bold = false, italic = false, underline = false, colorArgb = null, sizePx = 0) }
            // Clear whole-paragraph attributes (目录 level / alignment) only when the selection covers the line.
            val whole = from == 0 && to == b.plain.length
            list[k] = if (whole) b.copy(kind = TxtEditorModel.KIND_BODY, align = "left", spans = spans, version = b.version + 1)
            else b.copy(spans = spans, version = b.version + 1)
        }
        commitSameShape(list)
        clearPending()
    }

    // ============================================================ text editing

    /** Style newly typed text gets at [pos]. */
    private fun typingStyle(pos: DocPos, block: TxtBlock): TxtSpan {
        // The pending style mirrors the character before the caret when the caret is placed, so typed
        // text always uses it; bold/italic/color/underline toggles for a caret just flip the pending style.
        val p = pending()
        return TxtSpan(0, 0, "", p.bold, p.italic, p.underline, p.colorArgb, p.sizePx ?: 0)
    }

    private fun run(at: Int, text: String, style: TxtSpan): TxtSpan =
        TxtSpan(at, at + text.length, text, style.bold, style.italic, style.underline, style.colorArgb, style.sizePx)

    /**
     * Replaces the selected text (or inserts at the caret) with [text], which may contain newlines.
     * Typing inherits the pending style. Returns the caret after the edit.
     */
    fun replaceSelection(text: String): DocPos {
        if (blocks.isEmpty()) return DocPos(0, 0)
        val s = selectionStart(); val e = selectionEnd()
        val first = blocks[s.block]
        val typed = typingStyle(s, first)
        val pieces = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val list = blocks.toMutableList()
        var caret: DocPos
        val firstPiece = pieces[0]
        val lastPiece = pieces.last()

        if (pieces.size == 1 && s.block == e.block) {
            // Plain insert / replace inside one paragraph.
            var spans = removeRange(first.spans, s.offset, e.offset)
            spans = insertRun(spans, s.offset, firstPiece, typed)
            list[s.block] = first.copy(spans = spans, newline = spans.isEmpty(), version = first.version + 1)
            caret = DocPos(s.block, s.offset + firstPiece.length)
            commitSameShape(list)
        } else {
            // The edit spans paragraphs or introduces newlines: everything from the first paragraph's
            // head to the last paragraph's tail becomes one paragraph, which is then split at `cut`.
            val tailFrom: TxtBlock = if (s.block == e.block) first else blocks[e.block]
            val tailLen = tailFrom.plain.length
            // The tail keeps its offsets inside its own paragraph for now; it is shifted right by [joinedLen] below.
            val tail = cutSpans(tailFrom.spans, if (s.block == e.block) e.offset else 0, tailLen, shift = if (s.block == e.block) e.offset else 0)
            val headEnd = first.plain.length
            var spans = removeRange(first.spans, s.offset, headEnd)
            spans = insertRun(spans, s.offset, firstPiece, typed)
            val joinedLen = s.offset + firstPiece.length
            spans = normalize(spans + tail.map { it.copy(start = it.start + joinedLen, end = it.end + joinedLen) })
            val joined = spans.lastOrNull()?.end ?: joinedLen
            val headSpans = cutSpans(spans, 0, joinedLen)
            val restSpans = cutSpans(spans, joinedLen, joined, shift = joinedLen)
            list[s.block] = first.copy(spans = headSpans, newline = headSpans.isEmpty(), version = first.version + 1)
            val insertAt = s.block + 1
            if (e.block > s.block) repeat(e.block - s.block) { list.removeAt(s.block + 1) }
            // Middle pieces (everything between the first and the last piece) become their own paragraphs.
            var at = insertAt
            for (k in 1 until pieces.size - 1) {
                val mid = pieces[k]
                val nb = if (mid.isEmpty()) TxtBlock(version = 1)
                else TxtBlock(TxtEditorModel.KIND_BODY, listOf(run(0, mid, typed)), "left", newline = false, version = 1)
                list.add(at++, nb)
            }
            // The last piece carries the tail of the original paragraph.
            // With a single piece the typed text is already at the end of the head paragraph, so the tail is just the remainder.
            val lastSpans = if (pieces.size == 1 || lastPiece.isEmpty()) restSpans
            else normalize(listOf(run(0, lastPiece, typed)) + restSpans.map { it.copy(start = it.start + lastPiece.length, end = it.end + lastPiece.length) })
            // Only an in-paragraph split inherits the heading kind; after a merged selection the tail is body text.
            val lastKind = if (s.block == e.block) tailFrom.kind else TxtEditorModel.KIND_BODY
            val lastBlock = tailFrom.copy(kind = lastKind, spans = lastSpans, newline = lastSpans.isEmpty(), version = 1)
            list.add(at, lastBlock)
            caret = DocPos(at, if (pieces.size == 1) firstPiece.length else lastPiece.length)
            commitStructural(list)
        }
        anchor = caret; head = caret
        // Sticky style: typing continues with the style of the text just typed (or the char before the caret).
        val probe = if (caret.offset > 0) DocPos(caret.block, caret.offset - 1) else caret
        setPending(styleOf(probe))
        return caret
    }

    /** Merges paragraph [index] into [index] - 1, keeping both paragraphs' spans and styles. */
    private fun mergeUp(index: Int): DocPos {
        val prev = blocks[index - 1]
        val b = blocks[index]
        val prevLen = prev.plain.length
        val shifted = b.spans.map { it.copy(start = it.start + prevLen, end = it.end + prevLen) }
        val merged = normalize(prev.spans + shifted)
        val list = blocks.toMutableList()
        list[index - 1] = prev.copy(spans = merged, newline = merged.isEmpty(), version = prev.version + 1)
        list.removeAt(index)
        commitStructural(list)
        return DocPos(index - 1, prevLen)
    }

    /** Backspace at the caret (or removes the selection). Returns the new caret or null if nothing happened. */
    fun deleteBackward(): DocPos? = deleteImpl(forward = false)

    /** Forward delete at the caret (or removes the selection). */
    fun deleteForward(): DocPos? = deleteImpl(forward = true)

    private fun deleteImpl(forward: Boolean): DocPos? {
        if (hasSelection()) return replaceSelection("")
        val b = blocks.getOrNull(head.block) ?: return null
        val off = head.offset.coerceIn(0, b.plain.length)
        if (!forward) {
            if (off > 0) { anchor = DocPos(head.block, off - 1); head = DocPos(head.block, off); return replaceSelection("") }
            if (head.block == 0) return null
            val c = mergeUp(head.block); anchor = c; head = c
            return c
        }
        if (off < b.plain.length) { anchor = DocPos(head.block, off); head = DocPos(head.block, off + 1); return replaceSelection("") }
        if (head.block >= blocks.lastIndex) return null
        val c = mergeUp(head.block + 1); anchor = c; head = c
        return c
    }

    /** Serializes the document exactly like the old editor's save payload. */
    fun payload(): String {
        val json = org.json.JSONObject()
        json.put("text", TxtEditorModel.fullText(blocks))
        json.put("html", TxtEditorModel.toHtml(blocks))
        json.put("headings", org.json.JSONArray().also { arr ->
            for (b in blocks) {
                if (!b.isHeading) continue
                val t = b.plain.trim()
                if (t.isNotEmpty()) arr.put(org.json.JSONObject().put("t", t).put("l", b.kind))
            }
        })
        return json.toString()
    }
}
