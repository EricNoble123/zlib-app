package com.qgming.zlib.core.reader

import java.io.File
import java.nio.charset.Charset
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class TxtDocumentTest {

    @Test
    fun `splits utf8 chapters at heading lines`() = withText(UTF8_BOOK, Charsets.UTF_8) { file ->
        val document = assertNotNull(TxtDocument.open(file))
        assertEquals(2, document.chapters.size)
        assertEquals("第一章 起点", document.chapters[0].title)
        assertEquals("第二章 归途", document.chapters[1].title)
        val first = runBlocking { document.chapterText(0) }
        val paragraphs = first.blocks.map { it.text }
        assertTrue(paragraphs.any { it.contains("他推开门") })
        assertTrue(paragraphs.none { it.contains("风停了") }, "content must not cross into the next chapter")
        document.close()
    }

    @Test
    fun `detects gb18030 when the file is not valid utf8`() = withGB18030Book { file ->
        val document = assertNotNull(TxtDocument.open(file))
        assertEquals(2, document.chapters.size)
        val first = runBlocking { document.chapterText(0) }
        assertTrue(first.blocks.any { it.text.contains("他推开门") })
        document.close()
    }

    @Test
    fun `keeps paragraph breaks and indentation`() = withText(UTF8_BOOK, Charsets.UTF_8) { file ->
        val document = assertNotNull(TxtDocument.open(file))
        val text = runBlocking { document.chapterText(0) }
        assertTrue(text.blocks.size >= 2)
        document.close()
    }

    @Test
    fun `every line break starts a paragraph without blank lines`() = withText(
        "第一章 起点\n　　他推开门，雨声涌了进来。\n　　屋里没有人。\n",
        Charsets.UTF_8,
    ) { file ->
        val document = assertNotNull(TxtDocument.open(file))
        val texts = runBlocking { document.chapterText(0) }.blocks.map { it.text }
        assertTrue(texts.any { it == "他推开门，雨声涌了进来。" }, "lines must stay separate: $texts")
        assertTrue(texts.any { it == "屋里没有人。" }, "lines must stay separate: $texts")
        document.close()
    }

    @Test
    fun `joins english lines that are only hard wrapped`() = withText(
        "Chapter 1\nIt was a bright cold day in April and\nthe clocks were striking thirteen.\n\nA new paragraph follows.\n",
        Charsets.UTF_8,
    ) { file ->
        val document = assertNotNull(TxtDocument.open(file))
        val texts = runBlocking { document.chapterText(0) }.blocks.map { it.text }
        assertTrue(
            texts.any { it == "It was a bright cold day in April and the clocks were striking thirteen." },
            "a wrapped sentence must be rejoined: $texts",
        )
        assertTrue(texts.any { it == "A new paragraph follows." }, "paragraph start must not be merged: $texts")
        document.close()
    }

    @Test
    fun `falls back to paragraph chunks when a book has no headings`() {
        val body = buildString {
            repeat(2200) { append("这是一段没有任何标题的正文，用来验证回退分节是否会把整本书当成一章。").append('\n').append('\n') }
        }
        withText(body, Charsets.UTF_8) { file ->
            val document = assertNotNull(TxtDocument.open(file))
            assertTrue(document.chapters.size > 1, "a long book without headings must be split")
            document.close()
        }
    }

    @Test
    fun `empty file is rejected`() {
        val file = File.createTempFile("empty", ".txt")
        try {
            assertNull(TxtDocument.open(file))
        } finally {
            file.delete()
        }
    }

    private fun withGB18030Book(block: (File) -> Unit) {
        val charset = Charset.forName("GB18030")
        withText(GB18030_BOOK, charset, block)
    }

    private fun withText(content: String, charset: Charset, block: (File) -> Unit) {
        val file = File.createTempFile("book", ".txt")
        try {
            file.writeBytes(content.toByteArray(charset))
            block(file)
        } finally {
            file.delete()
        }
    }

    private companion object {
        const val UTF8_BOOK = """第一章 起点

　　他推开门，雨声涌了进来。

　　屋里没有人。

第二章 归途

　　风停了。
"""

        // Read and written as GB18030; only the encoder differs from the UTF-8 case.
        const val GB18030_BOOK = """第一章 起点

　　他推开门，雨声涌了进来。

第二章 归途

　　风停了。
"""
    }
}
