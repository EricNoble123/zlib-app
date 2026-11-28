package com.qgming.zlib.core.reader

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Prints what the parser makes of a book, so a layout problem can be diagnosed without a device.
 *
 * Not an assertion suite: it exists to be read. Run with
 * `gradlew :core:reader:testDebugUnitTest --tests "*DiagnosticTest*" -i --console=plain`.
 */
class DiagnosticTest {
    @Test
    fun dumpAnchoredBook() {
        val resource = javaClass.classLoader?.getResourceAsStream("test-anchored.epub")
        if (resource == null) {
            println("[diag] no sample book on the classpath, nothing to dump")
            return
        }
        val file = File.createTempFile("diag", ".epub")
        file.writeBytes(resource.use { it.readBytes() })
        val document = EpubDocument.open(file)
        if (document == null) {
            println("[diag] parser returned null")
            return
        }
        println("[diag] title=${document.title}")
        println("[diag] chapters=${document.chapters.size}")
        // The sample puts the whole book in one XHTML and splits it with nav anchors, plus a
        // page-list nav that must not be mistaken for chapters.
        assertEquals(3, document.chapters.size)
        document.chapters.forEach { chapter ->
            val text = kotlinx.coroutines.runBlocking { document.chapterText(chapter.index) }
            val blocks = text.blocks
            val chars = blocks.sumOf { it.text.length }
            val kinds = blocks.groupingBy { it.kind }.eachCount()
            println(
                "[diag] #%d %-24s blocks=%d chars=%d %s".format(
                    chapter.index,
                    chapter.title.take(24),
                    blocks.size,
                    chars,
                    kinds,
                ),
            )
            blocks.take(3).forEach { println("[diag]      ${it.kind} ${it.text.take(40)}") }
            assertTrue(chars > 0, "chapter ${chapter.index} has no text")
            assertEquals(TextKind.HEADING, blocks.first().kind)
            assertEquals(chapter.title, blocks.first().text)
        }
        document.close()
        file.delete()
    }
}
