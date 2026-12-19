package com.example.personalassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TxtEditorModelTest {
    private val sample = listOf(
        TxtBlock(TxtEditorModel.KIND_H1, listOf(TxtSpan(0, 5, bold = true)), "left"),
        TxtBlock(newline = true),
        TxtBlock(TxtEditorModel.KIND_BODY, listOf(
            TxtSpan(0, 3, colorArgb = 0xFFC62828.toInt()),
            TxtSpan(3, 6, bold = true, italic = true, underline = true),
            TxtSpan(6, 8, sizePx = 25),
        ), "center"),
        TxtBlock(TxtEditorModel.KIND_H2, listOf(TxtSpan(0, 4)), "right"),
        TxtBlock(TxtEditorModel.KIND_BODY, listOf(TxtSpan(0, 2))),
    )

    @Test fun htmlRoundTripsThroughParser() {
        val html = TxtEditorModel.toHtml(sample)
        val parsed = TxtEditorModel.parseHtml(html)
        assertEquals(sample.size, parsed.size)
        assertEquals("第一行目录", parsed[0].plain)
        assertEquals(TxtEditorModel.KIND_H1, parsed[0].kind)
        assertEquals(0xFFC62828.toInt(), parsed[2].spans[0].colorArgb)
        assertTrue(parsed[2].spans[1].bold && parsed[2].spans[1].italic && parsed[2].spans[1].underline)
        assertEquals(25, parsed[2].spans[2].sizePx)
        assertEquals("center", parsed[2].align)
        assertEquals("right", parsed[3].align)
        assertTrue(parsed[1].newline)
        assertEquals(TxtEditorModel.fullText(sample), TxtEditorModel.fullText(parsed))
    }

    @Test fun legacyHtmlFromOldEditorIsParsed() {
        val html = "<div><font color=\"#b58900\">package</font> demo;</div><div><br></div><div>\tX <span style=\"color: #6A1B9A\">width</span></div><h1>    title</h1>"
        val text = "package demo;\n\n\tX width\n    title"
        val blocks = TxtEditorModel.blocksFromSidecar(html, text)
        assertEquals(4, blocks.size)
        assertEquals(0xFFB58900.toInt(), blocks[0].spans[0].colorArgb)
        assertEquals("package demo;", blocks[0].plain)
        assertTrue(blocks[1].newline)
        assertEquals(0xFF6A1B9A.toInt(), blocks[2].spans[1].colorArgb)
        assertEquals(TxtEditorModel.KIND_H1, blocks[3].kind)
        assertEquals(text, TxtEditorModel.fullText(blocks))
    }

    @Test fun driftedSidecarFallsBackToPlainText() {
        val blocks = TxtEditorModel.blocksFromSidecar("<div>old</div><div>text</div>", "new\nfile\ncontents")
        assertEquals(listOf("new", "file", "contents"), blocks.map { it.plain })
        assertFalse(blocks.any { it.modified })
    }

    @Test fun glyphsMergeParagraphDefaults() {
        val h = TxtBlock(TxtEditorModel.KIND_H1, listOf(TxtSpan(0, 2), TxtSpan(2, 4, sizePx = 12)))
        val g = TxtEditorModel.glyphs(h)
        assertEquals(4, g.size)
        assertTrue(g[0].bold)
        assertEquals(TxtEditorModel.SIZE_H1_PX, g[1].sizePx)
        assertEquals(12, g[3].sizePx)
    }

    @Test fun escapingAndSpecialCases() {
        val blocks = listOf(
            TxtBlock(TxtEditorModel.KIND_BODY, listOf(TxtSpan(0, 5))),
            TxtBlock(newline = true),
            TxtBlock(TxtEditorModel.KIND_BODY, listOf(TxtSpan(0, 3, bold = true))),
        )
        val text = "a<b>&\n\n  x"
        val withHeader = listOf(TxtBlock(TxtEditorModel.KIND_BODY, listOf(TxtSpan(0, text.length)))) + blocks.drop(0)
        val html = TxtEditorModel.toHtml(withHeader)
        val parsed = TxtEditorModel.parseHtml(html)
        assertEquals(withHeader.map { it.plain }, parsed.map { it.plain })
    }

    @Test fun emptyDocumentYieldsNoBlocks() {
        assertTrue(TxtEditorModel.blocksFromText("").isEmpty())
    }
}
