package com.qgming.zlib.core.reader

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class HtmlBlocksTest {

    @Test
    fun `splits paragraphs and headings`() {
        val blocks = HtmlBlocks.parse("<html><body><h2>第一章</h2><p>第一段</p><p>第二段</p></body></html>")
        assertEquals(TextKind.HEADING, blocks[0].kind)
        assertEquals("第一章", blocks[0].text)
        assertEquals(listOf("第一段", "第二段"), blocks.filter { it.kind == TextKind.PARAGRAPH }.map { it.text })
    }

    @Test
    fun `drops scripts, styles and comments`() {
        val blocks = HtmlBlocks.parse(
            "<html><body><style>p{color:red}</style><script>alert('x')</script><!-- hidden --><p>正文</p></body></html>",
        )
        assertEquals(listOf("正文"), blocks.map { it.text })
    }

    @Test
    fun `resolves named entities and keeps them out of the parser`() {
        val blocks = HtmlBlocks.parse("<p>a&nbsp;b &mdash; c &unknown;d</p>")
        assertEquals(1, blocks.size)
        assertTrue(blocks[0].text.contains("a b"))
        assertTrue(blocks[0].text.contains("—"))
    }

    @Test
    fun `does not glue cjk text across a source newline`() {
        val blocks = HtmlBlocks.parse("<p>这是\n一段中文</p>")
        assertEquals("这是一段中文", blocks[0].text)
    }

    @Test
    fun `keeps a space the author typed between cjk characters`() {
        // Formatted source uses newlines for layout, but a space inside a line is content: dropping
        // it turned "第一章 两个爸爸" into "第一章两个爸爸" and disagreed with the same title in the toc.
        assertEquals("第一章 两个爸爸", HtmlBlocks.parse("<h2>第一章 两个爸爸</h2>")[0].text)
        assertEquals("时间 是有价值的", HtmlBlocks.parse("<p>时间  是有价值的</p>")[0].text)
    }

    @Test
    fun `handles list items and quotes`() {
        val blocks = HtmlBlocks.parse("<html><body><ul><li>甲</li><li>乙</li></ul><blockquote>引用</blockquote></body></html>")
        assertTrue(blocks.any { it.kind == TextKind.BULLET && it.text == "甲" })
        assertTrue(blocks.any { it.kind == TextKind.QUOTE && it.text == "引用" })
    }

    @Test
    fun `falls back to tag stripping for malformed markup`() {
        val blocks = HtmlBlocks.parse("<p>第一段<p>第二段")
        assertTrue(blocks.isNotEmpty())
        assertTrue(blocks.map { it.text }.any { it.contains("第一段") })
    }

    @Test
    fun `html without text yields no blocks`() {
        assertTrue(HtmlBlocks.parse("<html><body></body></html>").isEmpty())
    }

    @Test
    fun `remembers the anchor that opens a block`() {
        val blocks = HtmlBlocks.parse(
            "<html><body><h1 id=\"c1\">第一章</h1><p>正文</p><a id=\"c2\"/><p>第二章开头</p></body></html>",
        )
        assertEquals("c1", blocks.first { it.text == "第一章" }.anchor)
        assertEquals(null, blocks.first { it.text == "正文" }.anchor)
        // An empty <a id/> hands its anchor to the block that follows.
        assertEquals("c2", blocks.first { it.text == "第二章开头" }.anchor)
    }

    @Test
    fun `ignores a print page break inside a paragraph`() {
        val blocks = HtmlBlocks.parse("<p>前半<span id=\"page12\"/>后半</p>")
        assertEquals(1, blocks.size)
        assertEquals(null, blocks[0].anchor)
        assertTrue(blocks[0].text.contains("前半后半"))
    }
}
