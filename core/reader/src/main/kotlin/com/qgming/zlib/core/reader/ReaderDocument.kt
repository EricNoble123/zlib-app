package com.qgming.zlib.core.reader

import java.io.Closeable

/**
 * Local formats the built-in reader renders. Everything else keeps using the system viewer, so the
 * reader never has to pretend it can show a document it cannot parse.
 */
enum class ReaderFormat(val extension: String, val label: String) {
    EPUB("epub", "EPUB"),
    PDF("pdf", "PDF"),
    TXT("txt", "TXT"),
    ;

    companion object {
        fun of(extension: String): ReaderFormat? =
            entries.firstOrNull { it.extension.equals(extension, ignoreCase = true) }
    }
}

/**
 * A chapter of the book's own table of contents.
 *
 * [sections] are the entries nested under it, plus every repeat of a recurring title — a summary,
 * an affirmation, the manuscript the protagonist is reading, "So Be It". Books list those either
 * one level down in the nav or flat between the chapters; either way they belong to the chapter
 * they sit in. Treating them as chapters split a 25-chapter book into 39 rows of look-alike
 * "chapters" and hid the structure the reader is actually navigating.
 */
data class ReaderChapter(
    val index: Int,
    val title: String,
    val sections: List<ReaderSection> = emptyList(),
)

/** A nested table-of-contents entry: a jump target inside its chapter, not a chapter. */
data class ReaderSection(val title: String, val anchor: String?)

/** Block kinds the reader styles; deliberately small so parsing stays predictable. */
enum class TextKind { TITLE, HEADING, PARAGRAPH, QUOTE, BULLET, SEPARATOR }

/**
 * One display unit of a chapter.
 *
 * [anchor] is the `id`/`name` of the element that starts this block, when the source document has
 * one. A table of contents that points into the middle of a file (`chapter.xhtml#c3`) is resolved
 * against it, which is how one content document can hold many chapters.
 */
data class TextBlock(val kind: TextKind, val text: String, val anchor: String? = null)

data class ChapterText(val blocks: List<TextBlock> = emptyList(), val truncated: Boolean = false) {
    val isEmpty: Boolean
        get() = blocks.none { it.kind != TextKind.SEPARATOR && it.text.isNotBlank() }
}

/** A document opened from a local file. [close] releases the file handle and any private copy. */
sealed interface ReaderDocument : Closeable {
    val format: ReaderFormat
    val title: String
    val chapters: List<ReaderChapter>
}

/** Reflowable text (EPUB/TXT): chapters are read on demand so a large book never loads at once. */
interface TextDocument : ReaderDocument {
    suspend fun chapterText(index: Int): ChapterText
}

/** Fixed-layout PDF: one chapter per page, rendered as a bitmap at the requested width. */
interface PageDocument : ReaderDocument {
    val pageCount: Int

    /** Renders [index] into a bitmap no wider than [widthPx]; the caller owns the result. */
    suspend fun renderPage(index: Int, widthPx: Int): android.graphics.Bitmap?
}
