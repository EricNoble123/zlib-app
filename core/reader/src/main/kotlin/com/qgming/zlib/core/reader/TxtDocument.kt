package com.qgming.zlib.core.reader

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A plain-text book indexed by byte offsets.
 *
 * The file is scanned once to record chapter starts; each chapter is then decoded on demand, so a
 * 50 MB novel never has to sit in memory as a String.
 */
class TxtDocument private constructor(
    private val handle: RandomAccessFile,
    override val title: String,
    private val charset: Charset,
    private val ranges: List<ChapterRange>,
) : TextDocument {
    override val format: ReaderFormat = ReaderFormat.TXT
    override val chapters: List<ReaderChapter> =
        ranges.mapIndexed { index, range -> ReaderChapter(index, range.title) }

    private val lock = Mutex()

    override suspend fun chapterText(index: Int): ChapterText = withContext(Dispatchers.IO) {
        lock.withLock {
            val range = ranges.getOrNull(index) ?: return@withLock ChapterText()
            val length = (range.end - range.start).coerceAtLeast(0L)
            if (length == 0L) return@withLock ChapterText()
            val size = minOf(length, MAX_CHAPTER_BYTES.toLong()).toInt()
            val buffer = ByteArray(size)
            handle.seek(range.start)
            handle.readFully(buffer)
            val blocks = paragraphs(String(buffer, 0, size, charset))
            ChapterText(
                blocks = TextBlocks.splitOversized(dropRepeatedHeading(blocks, range.title)),
                truncated = length > size,
            )
        }
    }

    override fun close() {
        runCatching { handle.close() }
    }

    private data class ChapterRange(val start: Long, val end: Long, val title: String)

    companion object {
        const val MAX_FILE_BYTES = 256L * 1024 * 1024
        const val MAX_CHAPTER_BYTES = 4 * 1024 * 1024
        const val SCAN_BUFFER = 64 * 1024
        const val MAX_HEADING_BYTES = 200
        const val MAX_HEADING_CHARS = 48
        const val FALLBACK_CHUNK = 16L * 1024
        val GB18030: Charset = runCatching { Charset.forName("GB18030") }.getOrDefault(Charsets.UTF_8)

        private val HEADING = Regex(
            """^\s*(?:第\s*[0-9０-９零〇一二三四五六七八九十百千万两]{1,12}\s*[章节節回卷篇部集]""" +
                """|(?:Chapter|CHAPTER|Part|PART)\s+[0-9IVXLCivxlc]+""" +
                """|序章|楔子|引子|前言|序言|后记|後記|尾声|尾聲|番外|终章|終章)""",
        )

        fun open(file: File): TxtDocument? {
            if (!file.isFile || file.length() <= 0L || file.length() > MAX_FILE_BYTES) return null
            val handle = runCatching { RandomAccessFile(file, "r") }.getOrNull() ?: return null
            return try {
                val charset = detect(handle, file.length())
                val index = scan(handle, file.length(), charset)
                val ranges = index.chapters.ifEmpty { index.fallback }
                if (ranges.isEmpty()) {
                    handle.close()
                    return null
                }
                TxtDocument(handle, file.nameWithoutExtension, charset, ranges)
            } catch (_: Exception) {
                runCatching { handle.close() }
                null
            }
        }

        private fun detect(handle: RandomAccessFile, length: Long): Charset {
            val head = ByteArray(minOf(length, 64L * 1024).toInt())
            handle.seek(0)
            handle.readFully(head)
            if (head.size >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) {
                return Charsets.UTF_8
            }
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(head))
                Charsets.UTF_8
            } catch (_: CharacterCodingException) {
                GB18030
            }
        }

        private class Index(
            val chapters: List<ChapterRange>,
            val fallback: List<ChapterRange>,
        )

        /**
         * One pass over the file. Every line break is observed so chapter starts and paragraph
         * boundaries can both be derived without holding the text.
         */
        private fun scan(handle: RandomAccessFile, length: Long, charset: Charset): Index {
            val starts = mutableListOf<Pair<Long, String>>()
            val breaks = mutableListOf<Long>()
            val buffer = ByteArray(SCAN_BUFFER)
            val line = ByteArray(MAX_HEADING_BYTES * 2)
            var lineLength = 0
            var lineStart = 0L
            var lineOverflow = false
            var position = 0L

            fun finishLine(end: Long) {
                if (lineStart == 0L && lineLength == 0 && end == 0L) return
                if (!lineOverflow && lineLength <= MAX_HEADING_BYTES) {
                    val text = String(line, 0, lineLength, charset).trimEnd('\r')
                    val title = heading(text)
                    if (title != null) starts += lineStart to title
                    if (text.isBlank()) breaks += end
                }
            }

            handle.seek(0)
            while (true) {
                val read = handle.read(buffer)
                if (read <= 0) break
                for (offset in 0 until read) {
                    val byte = buffer[offset]
                    val absolute = position + offset
                    if (byte == '\n'.code.toByte()) {
                        finishLine(absolute + 1)
                        lineStart = absolute + 1
                        lineLength = 0
                        lineOverflow = false
                    } else if (lineLength < line.size) {
                        line[lineLength++] = byte
                    } else {
                        lineOverflow = true
                    }
                }
                position += read
            }
            finishLine(length)

            val chapters = if (starts.size >= 2) {
                starts.mapIndexed { index, (start, title) ->
                    val end = starts.getOrNull(index + 1)?.first ?: length
                    ChapterRange(start, end, title)
                }
            } else {
                emptyList()
            }
            return Index(chapters, fallbackChapters(breaks, length))
        }

        /** Books without headings are split at paragraph breaks so scrolling stays responsive. */
        private fun fallbackChapters(breaks: List<Long>, length: Long): List<ChapterRange> {
            if (length <= FALLBACK_CHUNK) return listOf(ChapterRange(0, length, ""))
            val ranges = mutableListOf<ChapterRange>()
            var start = 0L
            while (start < length) {
                val target = start + FALLBACK_CHUNK
                val breakAt = breaks.firstOrNull { it > target } ?: length
                val end = if (breakAt <= start) length else breakAt
                ranges += ChapterRange(start, end, "")
                start = end
            }
            return ranges
        }

        private fun heading(line: String): String? {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.length > MAX_HEADING_CHARS) return null
            if (!HEADING.containsMatchIn(trimmed)) return null
            val last = trimmed.last()
            if (last in "。！？；，、.,;:!?…") return null
            return trimmed
        }

        /**
         * Paragraph boundaries follow both blank lines and first-line indentation, so indented
         * Chinese novels and blank-line-separated text both keep their structure.
         */
        /** A heading line is already shown in the reader chrome, so it is not repeated in the body. */
        fun dropRepeatedHeading(blocks: List<TextBlock>, title: String): List<TextBlock> {
            val heading = title.trim()
            if (heading.isEmpty() || blocks.isEmpty()) return blocks
            return if (blocks.first().text.trim() == heading) blocks.drop(1) else blocks
        }

        /**
         * One line break is one paragraph.
         *
         * Chinese TXT novels mark paragraphs with a line break, not a blank line, and often carry
         * no indentation at all; joining such lines would turn a whole chapter into a single wall
         * of text. Only an ASCII line that stops mid-sentence is treated as a hard wrap and joined
         * to the next line, which keeps Gutenberg-style English files readable.
         */
        fun paragraphs(text: String): List<TextBlock> {
            val blocks = mutableListOf<TextBlock>()
            val paragraph = StringBuilder()
            fun flush() {
                val value = paragraph.toString().trim()
                paragraph.setLength(0)
                if (value.isNotEmpty() && blocks.size < 20_000) blocks += TextBlock(TextKind.PARAGRAPH, value)
            }
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trimEnd('\r').trim()
                if (line.isEmpty()) {
                    flush()
                    continue
                }
                if (paragraph.isNotEmpty()) {
                    if (isHardWrap(paragraph, line)) paragraph.append(' ') else flush()
                }
                paragraph.append(line)
            }
            flush()
            return blocks
        }

        /** True when [next] continues the ASCII word that [previous] stopped in the middle of. */
        internal fun isHardWrap(previous: CharSequence, next: String): Boolean {
            val last = previous.lastOrNull() ?: return false
            if (last.code >= 0x2E80 || !last.isLetterOrDigit()) return false
            val first = next.firstOrNull() ?: return false
            return first.isLowerCase() || first.isDigit()
        }
    }
}
