package com.qgming.zlib.core.reader

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class TextBlocksTest {

    @Test
    fun `keeps short paragraphs untouched`() {
        val blocks = listOf(
            TextBlock(TextKind.PARAGRAPH, "第一段。"),
            TextBlock(TextKind.QUOTE, "引用。"),
        )
        assertEquals(blocks, TextBlocks.splitOversized(blocks))
    }

    @Test
    fun `splits an oversized block at sentence ends without losing text`() {
        val sentence = "这是一句用来测试分割逻辑的话。"
        val original = sentence.repeat(300)
        val split = TextBlocks.splitOversized(listOf(TextBlock(TextKind.PARAGRAPH, original)))

        assertTrue(split.size > 1, "an oversized block must be split")
        assertTrue(split.all { it.text.length <= TextBlocks.MAX_PARAGRAPH_CHARS }, "pieces stay inside the limit")
        assertTrue(split.all { it.text.endsWith("。") }, "cuts land after a sentence end")
        assertEquals(original, split.joinToString("") { it.text }, "no character may be dropped")
    }

    @Test
    fun `only the first piece keeps the original kind`() {
        val original = "无标题的长段落。".repeat(400)
        val split = TextBlocks.splitOversized(listOf(TextBlock(TextKind.HEADING, original)))

        assertTrue(split.size > 1)
        assertEquals(TextKind.HEADING, split.first().kind)
        assertTrue(split.drop(1).all { it.kind == TextKind.PARAGRAPH }, "continuations are body text")
    }

    @Test
    fun `cuts at the limit when there is no sentence end`() {
        val original = "字".repeat(TextBlocks.MAX_PARAGRAPH_CHARS * 2 + 10)
        val split = TextBlocks.splitOversized(listOf(TextBlock(TextKind.PARAGRAPH, original)))

        assertEquals(3, split.size)
        assertTrue(split.all { it.text.length <= TextBlocks.MAX_PARAGRAPH_CHARS })
        assertEquals(original, split.joinToString("") { it.text })
    }
}
