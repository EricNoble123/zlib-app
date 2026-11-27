package com.qgming.zlib.core.model

/** Reading surface palettes; SYSTEM follows the app theme. */
enum class ReaderTheme { SYSTEM, PAPER, NIGHT, BLACK }

/** Persisted reading appearance; sizes are applied as sp, line height as a multiplier. */
data class ReaderPreferences(
    val fontSizeSp: Int = 18,
    val lineHeight: Float = 1.6f,
    val theme: ReaderTheme = ReaderTheme.SYSTEM,
) {
    val safeFontSizeSp: Int get() = fontSizeSp.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)

    val safeLineHeight: Float get() = lineHeight.coerceIn(MIN_LINE_HEIGHT, MAX_LINE_HEIGHT)

    companion object {
        const val MIN_FONT_SIZE = 13
        const val MAX_FONT_SIZE = 30
        const val MIN_LINE_HEIGHT = 1.2f
        const val MAX_LINE_HEIGHT = 2.2f
    }
}

/** Where the reader left off inside one local file. */
data class ReadingProgress(
    val chapter: Int = 0,
    /** Index of the first visible paragraph; used to restore the scroll position. */
    val block: Int = 0,
    val updatedAt: Long = 0,
)
