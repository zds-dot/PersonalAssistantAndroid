package com.example.personalassistant

/**
 * A styled text run inside a paragraph. `spans[k].start` is the absolute offset of `spans[k].text[0]`
 * inside the paragraph and runs are contiguous, so every paragraph owns its text.
 */
internal data class TxtSpan(
    val start: Int,
    val end: Int,
    val text: String = "",
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    /** ARGB color, or null to inherit the paragraph ink. */
    val colorArgb: Int? = null,
    /** Font size in px; 0 means "inherit the paragraph default". */
    val sizePx: Int = 0,
)

/**
 * One paragraph. [newline] is true for an empty line (the old editor wrote `<div><br></div>`), kept as a
 * separate flag so every element in the list is exactly one paragraph and the list can be fully lazy.
 * [version] is bumped whenever the paragraph is edited so only that row re-renders.
 */
internal data class TxtBlock(
    val kind: String = TxtEditorModel.KIND_BODY,
    val spans: List<TxtSpan> = emptyList(),
    val align: String = "left",
    val newline: Boolean = false,
    val version: Int = 0,
) {
    val plain: String get() = if (newline) "" else spans.joinToString("") { it.text }
    val isHeading: Boolean get() = kind == TxtEditorModel.KIND_H1 || kind == TxtEditorModel.KIND_H2
    val modified: Boolean get() = version > 0
    fun textLength(): Int = if (newline) 0 else spans.sumOf { it.text.length }
}

/** One character ready for drawing: its style is already merged with the paragraph default. */
internal data class TxtGlyph(
    val ch: Char,
    val bold: Boolean,
    val italic: Boolean,
    val underline: Boolean,
    val colorArgb: Int?,
    val sizePx: Int,
)

/**
 * Text model for the virtualized TXT editor.
 *
 * The previous editor was a single `contenteditable` WebView; for long novels that meant one huge
 * editable text node and no lazy layout, which made touch scrolling lag badly. The model here splits
 * the document into paragraphs so the Compose list can lay out and draw only the visible ones.
 */
internal object TxtEditorModel {
    const val KIND_BODY = "div"
    const val KIND_H1 = "h1"
    const val KIND_H2 = "h2"
    const val SIZE_BODY_PX = 18
    const val SIZE_H1_PX = 30
    const val SIZE_H2_PX = 24
    const val LEVEL_H1 = 6
    const val LEVEL_H2 = 4
    val FONT_SIZES = intArrayOf(12, 15, 18, 21, 25, 30, 36)
    val DEFAULT_INK = 0xFF302D27.toInt()

    fun naturalSize(kind: String): Int = when (kind) {
        KIND_H1 -> SIZE_H1_PX
        KIND_H2 -> SIZE_H2_PX
        else -> SIZE_BODY_PX
    }

    fun kindForLevel(level: Int): String = when {
        level >= LEVEL_H1 -> KIND_H1
        level == LEVEL_H2 -> KIND_H2
        else -> KIND_BODY
    }

    // ---------------------------------------------------------------- HTML parsing

    private class Attrs {
        var bold = false
        var italic = false
        var underline = false
        var color: Int? = null
        var sizePx = 0
    }

    private class PendingRun(val start: Int, val end: Int, val attrs: Attrs)

    /** Converts the sidecar HTML produced by the (old) WebView editor into paragraphs. */
    fun parseHtml(html: String): List<TxtBlock> {
        val out = ArrayList<TxtBlock>(1024)
        val text = StringBuilder(256)
        val runs = ArrayList<PendingRun>(4)
        var blockKind = KIND_BODY
        var blockAlign = "left"
        var haveBlock = false
        val stack = ArrayList<Attrs>(6)
        fun top() = stack.lastOrNull() ?: Attrs()
        fun push(a: Attrs) { stack.add(a) }
        fun pop() { if (stack.isNotEmpty()) stack.removeAt(stack.size - 1) }

        fun flushBlock() {
            if (haveBlock || text.isNotEmpty()) {
                val spans = runs.map { TxtSpan(it.start, it.end, text.substring(it.start, it.end), it.attrs.bold, it.attrs.italic, it.attrs.underline, it.attrs.color, it.attrs.sizePx) }
                out.add(TxtBlock(blockKind, spans, blockAlign, newline = text.isEmpty()))
            }
            text.setLength(0); runs.clear()
            blockKind = KIND_BODY; blockAlign = "left"; haveBlock = false
        }

        fun emitText(raw: String) {
            if (raw.isEmpty()) return
            val a = top()
            val start = text.length
            text.append(raw)
            runs.add(PendingRun(start, text.length, a))
        }

        fun beginBlock(kind: String?, align: String?) {
            if (kind == "br") {
                // `<br>` ends the current line, like a newline in the text flow.
                flushBlock()
                return
            }
            if (haveBlock || text.isNotEmpty()) flushBlock()
            kind?.let { blockKind = it }
            align?.let { blockAlign = it }
            haveBlock = true
        }

        var i = 0
        val n = html.length
        while (i < n) {
            val c = html[i]
            if (c == '<') {
                val close = html.indexOf('>', i + 1)
                if (close < 0) { emitText(html.substring(i)); break }
                var tag = html.substring(i + 1, close).trim()
                i = close + 1
                if (tag.startsWith("!")) {
                    if (tag.startsWith("!--")) {
                        val end = html.indexOf("-->", i)
                        i = if (end < 0) n else end + 3
                    }
                    continue
                }
                if (tag.endsWith("/")) tag = tag.dropLast(1).trim()
                val closing = tag.startsWith("/")
                val name = (if (closing) tag.substring(1) else tag).substringBefore(' ').substringBefore('\t').lowercase()
                val rest = tag.substringAfter(' ', "")
                if (!closing) {
                    when (name) {
                        "div", "p", "h3", "h4", "h5", "h6" -> beginBlock(KIND_BODY, alignOf(rest))
                        "h1" -> beginBlock(KIND_H1, alignOf(rest))
                        "h2" -> beginBlock(KIND_H2, alignOf(rest))
                        "br" -> beginBlock("br", null)
                        "b", "strong" -> push(Attrs().apply { bold = true })
                        "i", "em" -> push(Attrs().apply { italic = true })
                        "u", "ins" -> push(Attrs().apply { underline = true })
                        "span", "font", "a" -> {
                            val a = Attrs()
                            parseAttrs(name, rest, a)
                            push(a)
                        }
                        else -> push(Attrs())
                    }
                } else {
                    if (name == "div" || name == "p" || name == "h1" || name == "h2" || name == "h3" || name == "h4" || name == "h5" || name == "h6") {
                        flushBlock()
                    } else if (name != "br") {
                        pop()
                    }
                }
            } else if (c == '&') {
                val semi = html.indexOf(';', i + 1)
                if (semi in (i + 2)..(i + 10)) {
                    val decoded = decodeEntity(html.substring(i + 1, semi))
                    if (decoded != null) { emitText(decoded); i = semi + 1; continue }
                }
                emitText("&"); i++
            } else {
                val nextLt = html.indexOf('<', i).let { if (it < 0) n else it }
                val nextAmp = html.indexOf('&', i).let { if (it < 0) n else it }
                val end = minOf(nextLt, nextAmp)
                emitText(html.substring(i, end)); i = end
            }
        }
        flushBlock()
        return out
    }

    private fun parseAttrs(tagName: String, rest: String, a: Attrs) {
        if (rest.isEmpty()) return
        val styleStart = rest.indexOf("style=", ignoreCase = true)
        if (styleStart >= 0) {
            val quote = rest.getOrNull(styleStart + 6)
            val body = if (quote == '"' || quote == '\'') rest.substring(styleStart + 7).substringBefore(quote)
            else rest.substring(styleStart + 6).trim().substringBefore(' ')
            for (decl in body.split(';')) {
                val idx = decl.indexOf(':')
                if (idx < 0) continue
                val prop = decl.substring(0, idx).trim().lowercase()
                val value = decl.substring(idx + 1).trim()
                when (prop) {
                    "font-weight" -> if (value == "bold" || value == "bolder" || (value.toIntOrNull() ?: 0) >= 600) a.bold = true
                    "font-style" -> if (value.startsWith("italic") || value.startsWith("oblique")) a.italic = true
                    "text-decoration" -> if (value.contains("underline")) a.underline = true
                    "color" -> parseCssColor(value)?.let { a.color = it }
                    "font-size" -> parseSizePx(value)?.let { a.sizePx = it }
                }
            }
        }
        if (tagName == "font") {
            val colorIdx = rest.indexOf("color=", ignoreCase = true)
            if (colorIdx >= 0) {
                val q = rest.getOrNull(colorIdx + 6)
                val v = if (q == '"' || q == '\'') rest.substring(colorIdx + 7).substringBefore(q) else rest.substring(colorIdx + 6).substringBefore(' ')
                parseCssColor(v)?.let { a.color = it }
            }
        }
    }

    private fun parseCssColor(value: String): Int? {
        val v = value.trim()
        if (v.startsWith("#")) {
            val hex = v.substring(1)
            val rgb = when (hex.length) {
                3 -> hex.map { "$it$it" }.joinToString("")
                6 -> hex
                8 -> hex.substring(2)
                else -> return null
            }
            return rgb.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() }
        }
        if (v.startsWith("rgb", ignoreCase = true)) {
            val m = Regex("rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)").find(v) ?: return null
            val r = m.groupValues[1].toInt(); val g = m.groupValues[2].toInt(); val b = m.groupValues[3].toInt()
            return (0xFF000000.toInt() or (r shl 16) or (g shl 8) or b)
        }
        return null
    }

    private fun parseSizePx(value: String): Int? {
        val v = value.trim().lowercase()
        return when {
            v.endsWith("px") -> v.dropLast(2).trim().toFloatOrNull()?.toInt()
            v.endsWith("em") -> v.dropLast(2).trim().toFloatOrNull()?.let { (SIZE_BODY_PX * it).toInt() }
            v.endsWith("rem") -> v.dropLast(3).trim().toFloatOrNull()?.let { (SIZE_BODY_PX * it).toInt() }
            v.endsWith("%") -> v.dropLast(1).trim().toFloatOrNull()?.let { (SIZE_BODY_PX * it / 100f).toInt() }
            else -> null
        }
    }

    private fun alignOf(rest: String): String? {
        if (rest.isEmpty()) return null
        val m = Regex("text-align\\s*:\\s*([a-z]+)").find(rest) ?: return null
        return when (m.groupValues[1]) {
            "center" -> "center"
            "right", "end" -> "right"
            "left", "start" -> "left"
            else -> null
        }
    }

    private fun decodeEntity(name: String): String? = when {
        name == "amp" -> "&"
        name == "lt" -> "<"
        name == "gt" -> ">"
        name == "quot" -> "\""
        name == "apos" -> "'"
        name == "nbsp" -> " "
        name.startsWith("#x") || name.startsWith("#X") -> name.substring(2).toIntOrNull(16)?.let { if (it in 0..0x10FFFF) String(Character.toChars(it)) else null }
        name.startsWith("#") -> name.substring(1).toIntOrNull()?.let { if (it in 0..0x10FFFF) String(Character.toChars(it)) else null }
        else -> null
    }

    // ---------------------------------------------------------------- plain text -> blocks

    /** One line per paragraph: an empty line is its own `<br>` block, like the old editor's markup. */
    fun blocksFromText(text: String): List<TxtBlock> {
        val out = ArrayList<TxtBlock>(text.length / 32 + 8)
        if (text.isEmpty()) return out
        for (line in text.split('\n')) {
            if (line.isEmpty()) out.add(TxtBlock(newline = true))
            else out.add(TxtBlock(KIND_BODY, listOf(TxtSpan(0, line.length, line))))
        }
        return out
    }

    /**
     * Restores a saved sidecar, but keeps the line structure identical to the plain text that was read
     * from the TXT file (the TXT is the source of truth for content, the sidecar only carries styling).
     */
    fun blocksFromSidecar(html: String, originalText: String): List<TxtBlock> {
        val parsed = parseHtml(html)
        val originalLines = if (originalText.isEmpty()) emptyList() else originalText.split('\n')
        // Flatten parsed `<br>`-separated fragments back to lines for comparison.
        val parsedLines = ArrayList<TxtBlock>(parsed.size)
        for (b in parsed) {
            if (b.newline || b.plain.isEmpty()) parsedLines.add(TxtBlock(newline = true)) else parsedLines.add(b)
        }
        if (parsedLines.size == originalLines.size) {
            var ok = true
            for (k in originalLines.indices) {
                if (parsedLines[k].plain != originalLines[k]) { ok = false; break }
            }
            if (ok) return parsedLines
        }
        // Content drifted (e.g. the TXT was edited elsewhere): plain text wins, keep styling only where unambiguous.
        return blocksFromText(originalText)
    }

    // ---------------------------------------------------------------- block -> HTML sidecar

    private fun escText(s: String): String = buildString(s.length + 16) {
        for (ch in s) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            else -> append(ch)
        }
    }

    fun colorHex(argb: Int): String = String.format("#%06X", argb and 0xFFFFFF)

    /**
     * Writes the markup the old WebView editor produced (`<div>`, `<h1>`, `<span style="...">`), so the
     * sidecar stays readable by older builds and [parseHtml] round-trips it losslessly.
     */
    fun toHtml(blocks: List<TxtBlock>): String = buildString(blocks.size * 40) {
        for (b in blocks) {
            val tag = if (b.isHeading) b.kind else "div"
            if (b.align == "center" || b.align == "right") append('<').append(tag).append(" style=\"text-align:").append(b.align).append("\">")
            else append('<').append(tag).append('>')
            if (b.newline && b.kind == KIND_BODY && b.align == "left") {
                append("<br>")
            } else if (b.newline || b.plain.isEmpty()) {
                // Styled empty line (heading / aligned): keep the element so alignment and kind survive a reload.
            } else {
                val text = b.plain
                val natural = naturalSize(b.kind)
                var plainStart = -1
                fun flushPlain(end: Int) {
                    if (plainStart < 0) return
                    append(escText(text.substring(plainStart, end)))
                    plainStart = -1
                }
                for (sp in b.spans) {
                    val size = if (sp.sizePx > 0) sp.sizePx else natural
                    val sb = StringBuilder()
                    if (sp.bold && !b.isHeading) sb.append("font-weight: 700;")
                    if (sp.italic) sb.append("font-style: italic;")
                    if (sp.underline) sb.append("text-decoration: underline;")
                    sp.colorArgb?.let { sb.append("color: ").append(colorHex(it)).append(';') }
                    if (size != natural) sb.append("font-size: ").append(size).append("px;")
                    // (size == natural) is the paragraph default and needs no explicit declaration.
                    if (sb.isEmpty()) {
                        if (plainStart < 0) plainStart = sp.start
                    } else {
                        flushPlain(sp.start)
                        val run = text.substring(sp.start, sp.end)
                        append("<span style=\"").append(sb.toString().trim()).append("\">").append(escText(run)).append("</span>")
                    }
                }
                flushPlain(text.length)
            }
            append("</").append(tag).append('>')
        }
    }

    /** Full plain text of the document: one line per block, joined with `\n`. */
    fun fullText(blocks: List<TxtBlock>): String = buildString(blocks.size * 48) {
        for (i in blocks.indices) {
            if (i > 0) append('\n')
            append(blocks[i].plain)
        }
    }

    // ---------------------------------------------------------------- drawing

    /** Expands a paragraph into per-character glyphs with styles merged and the paragraph default applied. */
    fun glyphs(b: TxtBlock): List<TxtGlyph> {
        if (b.newline) return emptyList()
        if (b.newline || b.plain.isEmpty()) return emptyList()
        val out = ArrayList<TxtGlyph>(b.textLength())
        val natural = naturalSize(b.kind)
        for (sp in b.spans) {
            val size = if (sp.sizePx > 0) sp.sizePx else natural
            val bold = sp.bold || b.isHeading
            for (ch in sp.text) out.add(TxtGlyph(ch, bold, sp.italic, sp.underline, sp.colorArgb, size))
        }
        return out
    }
}
