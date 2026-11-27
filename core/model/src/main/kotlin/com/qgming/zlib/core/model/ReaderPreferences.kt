package com.qgming.zlib.core.model

/** Reading surface palettes; SYSTEM follows the app theme. */
enum class ReaderTheme { SYSTEM, PAPER, NIGHT, BLACK }

/**
 * Persisted reading appearance; sizes are applied as sp, line height as a multiplier.
 *
 * The knobs mirror the ones a paper-like reader is expected to expose: text size, leading,
 * paragraph gap, side margin and whether paragraphs keep their two-character indent. Page-level
 * layout is derived from these values, so changing any of them re-paginates the chapter.
 */
data class ReaderPreferences(
    val fontSizeSp: Int = 18,
    val lineHeight: Float = 1.6f,
    val theme: ReaderTheme = ReaderTheme.SYSTEM,
    val paragraphSpacingDp: Int = 6,
    val marginDp: Int = 20,
    val firstLineIndent: Boolean = true,
    val showFooter: Boolean = true,
) {
    val safeFontSizeSp: Int get() = fontSizeSp.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)

    val safeLineHeight: Float get() = lineHeight.coerceIn(MIN_LINE_HEIGHT, MAX_LINE_HEIGHT)

    val safeParagraphSpacingDp: Int get() = paragraphSpacingDp.coerceIn(MIN_PARAGRAPH_SPACING, MAX_PARAGRAPH_SPACING)

    val safeMarginDp: Int get() = marginDp.coerceIn(MIN_MARGIN, MAX_MARGIN)

    companion object {
        const val MIN_FONT_SIZE = 13
        const val MAX_FONT_SIZE = 30
        const val MIN_LINE_HEIGHT = 1.2f
        const val MAX_LINE_HEIGHT = 2.2f
        const val MIN_PARAGRAPH_SPACING = 0
        const val MAX_PARAGRAPH_SPACING = 18
        const val MIN_MARGIN = 12
        const val MAX_MARGIN = 40
    }
}

/** Where the reader left off inside one local file. */
data class ReadingProgress(
    val chapter: Int = 0,
    /**
     * Index of the source paragraph the visible page starts at. Pages are re-flowed from this
     * anchor, so a saved position survives a text-size or window change.
     */
    val block: Int = 0,
    val updatedAt: Long = 0,
)
