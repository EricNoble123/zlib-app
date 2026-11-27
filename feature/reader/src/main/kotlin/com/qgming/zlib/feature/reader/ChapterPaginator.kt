package com.qgming.zlib.feature.reader

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import com.qgming.zlib.core.reader.TextBlock
import com.qgming.zlib.core.reader.TextKind

/** One rendered chunk of a paragraph; a long paragraph is split across pages. */
internal data class PageBlock(val kind: TextKind, val text: String, val style: TextStyle)

internal data class ReaderPage(
    val blocks: List<PageBlock>,
    /** Source paragraph the page starts at, used to persist and restore the position. */
    val anchor: Int,
)

/** The slice of a text layout pagination depends on; kept narrow so it can be faked in tests. */
internal interface LineMetrics {
    val lineCount: Int
    fun top(line: Int): Float
    fun bottom(line: Int): Float
    fun startOffset(line: Int): Int
    fun endOffset(line: Int): Int
}

private class LayoutMetrics(private val layout: TextLayoutResult) : LineMetrics {
    override val lineCount: Int get() = layout.lineCount
    override fun top(line: Int): Float = layout.getLineTop(line)
    override fun bottom(line: Int): Float = layout.getLineBottom(line)
    override fun startOffset(line: Int): Int = layout.getLineStart(line)
    override fun endOffset(line: Int): Int = layout.getLineEnd(line)
}

/**
 * Splits a chapter into screens.
 *
 * The measurement is the real one: every block is laid out with the same [TextStyle] and width the
 * screen will use, so the page break lands where the text actually ends. Paragraphs taller than the
 * remaining space are cut on a line boundary by character range instead of being clipped, which
 * keeps every character on exactly one page.
 */
internal object ChapterPaginator {

    fun paginate(
        blocks: List<TextBlock>,
        measurer: TextMeasurer,
        widthPx: Int,
        heightPx: Int,
        paragraphGapPx: Float,
        separatorHeightPx: Float,
        styleOf: (TextBlock) -> TextStyle,
    ): List<ReaderPage> {
        if (widthPx <= 0 || heightPx <= 0) return fallback(blocks, styleOf)
        return paginateWith(blocks, heightPx.toFloat(), paragraphGapPx, separatorHeightPx, styleOf) { text, style ->
            LayoutMetrics(
                measurer.measure(
                    text = AnnotatedString(text),
                    style = style,
                    constraints = Constraints(maxWidth = widthPx),
                ),
            )
        }
    }

    internal fun paginateWith(
        blocks: List<TextBlock>,
        heightPx: Float,
        paragraphGapPx: Float,
        separatorHeightPx: Float,
        styleOf: (TextBlock) -> TextStyle,
        measure: (String, TextStyle) -> LineMetrics,
    ): List<ReaderPage> {
        if (blocks.isEmpty()) return emptyList()
        if (heightPx <= 0f) return fallback(blocks, styleOf)

        val pages = mutableListOf<ReaderPage>()
        var current = mutableListOf<PageBlock>()
        var anchor = -1
        var used = 0f

        fun flush() {
            if (current.isEmpty()) return
            pages += ReaderPage(current, anchor.coerceAtLeast(0))
            current = mutableListOf()
            anchor = -1
            used = 0f
        }

        blocks.forEachIndexed { index, block ->
            if (block.kind == TextKind.SEPARATOR) {
                val gap = if (current.isEmpty()) 0f else paragraphGapPx
                if (current.isNotEmpty() && used + gap + separatorHeightPx > heightPx) flush()
                if (current.isEmpty()) anchor = index else used += paragraphGapPx
                current += PageBlock(TextKind.SEPARATOR, "", styleOf(block))
                used += separatorHeightPx
                return@forEachIndexed
            }
            val style = styleOf(block)
            val metrics = measure(block.text, style)
            if (metrics.lineCount <= 0) return@forEachIndexed
            var line = 0
            var firstPiece = true
            while (line < metrics.lineCount) {
                val pageStart = current.isEmpty()
                val gap = if (pageStart) 0f else paragraphGapPx
                val available = heightPx - used - gap
                var end = line
                while (end < metrics.lineCount) {
                    val height = metrics.bottom(end) - metrics.top(line)
                    if (height > available) break
                    end++
                }
                if (end == line) {
                    if (!pageStart) {
                        flush()
                        continue
                    }
                    // A single line is taller than the page: place it anyway to guarantee progress.
                    end = line + 1
                }
                if (pageStart) anchor = index else used += paragraphGapPx
                current += PageBlock(
                    kind = block.kind,
                    text = block.text.substring(
                        metrics.startOffset(line).coerceIn(0, block.text.length),
                        metrics.endOffset(end - 1).coerceIn(0, block.text.length),
                    ),
                    // Only the first piece keeps the two-character indent of a new paragraph.
                    style = if (firstPiece) style else style.withoutIndent(),
                )
                used += metrics.bottom(end - 1) - metrics.top(line)
                firstPiece = false
                line = end
                if (line < metrics.lineCount) flush()
            }
        }
        flush()
        return pages.ifEmpty { fallback(blocks, styleOf) }
    }

    private fun fallback(blocks: List<TextBlock>, styleOf: (TextBlock) -> TextStyle): List<ReaderPage> =
        if (blocks.isEmpty()) emptyList()
        else listOf(ReaderPage(blocks.map { PageBlock(it.kind, it.text, styleOf(it)) }, 0))

    private fun TextStyle.withoutIndent(): TextStyle =
        if (textIndent == null) this else copy(textIndent = null)
}
