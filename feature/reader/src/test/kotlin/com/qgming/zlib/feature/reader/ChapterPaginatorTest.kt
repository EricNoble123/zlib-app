package com.qgming.zlib.feature.reader

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.sp
import com.qgming.zlib.core.reader.TextBlock
import com.qgming.zlib.core.reader.TextKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChapterPaginatorTest {

    private val style = TextStyle(textIndent = TextIndent(firstLine = 2.sp))

    private fun styleOf(block: TextBlock): TextStyle =
        if (block.kind == TextKind.PARAGRAPH) style else style.copy(textIndent = null)

    /** Ten characters per line, twenty pixels per line. */
    private fun metrics(text: String): LineMetrics = object : LineMetrics {
        private val perLine = 10
        private val lineHeight = 20f
        override val lineCount: Int = maxOf(1, (text.length + perLine - 1) / perLine)
        override fun top(line: Int): Float = line * lineHeight
        override fun bottom(line: Int): Float = (line + 1) * lineHeight
        override fun startOffset(line: Int): Int = (line * perLine).coerceAtMost(text.length)
        override fun endOffset(line: Int): Int = ((line + 1) * perLine).coerceAtMost(text.length)
    }

    private fun paginate(blocks: List<TextBlock>, height: Float, gap: Float = 0f): List<ReaderPage> =
        ChapterPaginator.paginateWith(
            blocks = blocks,
            heightPx = height,
            paragraphGapPx = gap,
            separatorHeightPx = 20f,
            styleOf = ::styleOf,
            measure = { text, _ -> metrics(text) },
        )

    @Test
    fun shortChapterFitsOnePage() {
        val blocks = listOf(
            TextBlock(TextKind.PARAGRAPH, "第一段"),
            TextBlock(TextKind.PARAGRAPH, "第二段"),
        )
        val pages = paginate(blocks, height = 400f)
        assertEquals(1, pages.size)
        assertEquals(listOf("第一段", "第二段"), pages.single().blocks.map { it.text })
        assertEquals(0, pages.single().anchor)
    }

    @Test
    fun longParagraphIsSplitWithoutLosingCharacters() {
        val text = (1..95).joinToString("") { (it % 10).toString() }
        val pages = paginate(listOf(TextBlock(TextKind.PARAGRAPH, text)), height = 120f)
        assertEquals(2, pages.size, "120px fits six lines of 20px, so 95 chars need two pages")
        assertEquals(text, pages.flatMap { page -> page.blocks }.joinToString("") { it.text })
        // The second piece must not re-indent: it continues the same paragraph.
        assertEquals(null, pages[1].blocks.single().style.textIndent)
        assertEquals(style.textIndent, pages[0].blocks.single().style.textIndent)
    }

    @Test
    fun pageBreakNeverDuplicatesOrSkipsALine() {
        val text = (1..300).joinToString("") { ('a' + it % 26).toString() }
        val pages = paginate(listOf(TextBlock(TextKind.PARAGRAPH, text)), height = 100f)
        assertTrue(pages.size > 3)
        val reassembled = pages.flatMap { it.blocks }.joinToString("") { it.text }
        assertEquals(text, reassembled)
        // Anchors stay non-decreasing so a saved position always resolves to a page at or after it.
        val anchors = pages.map { it.anchor }
        assertEquals(anchors.sorted(), anchors)
    }

    @Test
    fun paragraphTallerThanPageStillMakesProgress() {
        val blocks = listOf(TextBlock(TextKind.PARAGRAPH, "一".repeat(40)))
        // A 5px page cannot hold a 20px line; the paginator must still advance instead of looping.
        // Forty characters are four lines, so the forced-one-line fallback yields four pages.
        val pages = paginate(blocks, height = 5f)
        assertEquals(4, pages.size)
        assertEquals("一".repeat(40), pages.joinToString("") { it.blocks.joinToString("") { b -> b.text } })
    }

    @Test
    fun paragraphGapPushesBlocksToTheNextPage() {
        val blocks = listOf(
            TextBlock(TextKind.PARAGRAPH, "甲".repeat(10)),
            TextBlock(TextKind.PARAGRAPH, "乙".repeat(10)),
        )
        // Two lines fit exactly; the gap between them does not.
        val pages = paginate(blocks, height = 45f, gap = 10f)
        assertEquals(2, pages.size)
        assertEquals("乙".repeat(10), pages[1].blocks.single().text)
    }

    @Test
    fun separatorIsASingleBlockOnOnePage() {
        val blocks = listOf(
            TextBlock(TextKind.PARAGRAPH, "前"),
            TextBlock(TextKind.SEPARATOR, ""),
            TextBlock(TextKind.PARAGRAPH, "后"),
        )
        val pages = paginate(blocks, height = 400f)
        assertEquals(1, pages.size)
        assertEquals(3, pages.single().blocks.size)
        assertTrue(pages.single().blocks[1].text.isEmpty())
    }

    @Test
    fun emptyChapterProducesNoPages() {
        assertTrue(paginate(emptyList(), height = 400f).isEmpty())
    }
}
