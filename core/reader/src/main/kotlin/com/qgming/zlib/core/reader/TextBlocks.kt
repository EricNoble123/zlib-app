package com.qgming.zlib.core.reader

/**
 * Keeps a single paragraph from swallowing a whole chapter.
 *
 * Some EPUBs are converted from PDF or from a single `<div>` of pre-wrapped text, which leaves one
 * text block holding thousands of characters. Rendered as one paragraph it reads as a wall of text
 * with no breaks at all; splitting it on sentence ends restores the paragraph rhythm the reader
 * expects without touching well-formed books.
 */
internal object TextBlocks {

    /** Paragraphs longer than this are split; normal book paragraphs stay far below it. */
    const val MAX_PARAGRAPH_CHARS = 1200

    fun splitOversized(blocks: List<TextBlock>, limit: Int = MAX_PARAGRAPH_CHARS): List<TextBlock> {
        if (limit <= 0 || blocks.none { it.text.length > limit }) return blocks
        val out = ArrayList<TextBlock>(blocks.size + blocks.size / 4)
        for (block in blocks) {
            if (block.text.length <= limit) {
                out += block
                continue
            }
            var start = 0
            val text = block.text
            while (start < text.length) {
                val end = cut(text, start, limit)
                val piece = text.substring(start, end).trim()
                if (piece.isNotEmpty()) {
                    // Continuation pieces are plain paragraphs: the title style must not repeat.
                    out += TextBlock(
                        kind = if (start == 0) block.kind else TextKind.PARAGRAPH,
                        text = piece,
                        anchor = if (start == 0) block.anchor else null,
                    )
                }
                start = end
            }
        }
        return out
    }

    /** Prefers a sentence end in the second half of the window, otherwise cuts at the limit. */
    private fun cut(text: String, start: Int, limit: Int): Int {
        val hardEnd = minOf(start + limit, text.length)
        if (hardEnd >= text.length) return text.length
        val window = text.substring(start, hardEnd)
        val earliest = window.length * 2 / 5
        for (index in window.length - 1 downTo earliest) {
            if (window[index] in SENTENCE_END) {
                var end = start + index + 1
                // Keep a closing quote or bracket attached to the sentence it closes.
                while (end < text.length && text[end] in CLOSERS) end++
                return end
            }
        }
        return hardEnd
    }

    private const val SENTENCE_END = "。！？…；.!?;"
    private const val CLOSERS = "”’」』）)》】\"'"
}
