package com.qgming.zlib.core.reader

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class EpubDocumentTest {

    @Test
    fun `reads title, spine order and nav chapter names`() = withBook { file ->
        val document = assertNotNull(EpubDocument.open(file))
        assertEquals("测试书", document.title)
        assertEquals(2, document.chapters.size)
        assertEquals("第一章 起点", document.chapters[0].title)
        assertEquals("第二章 归途", document.chapters[1].title)
        document.close()
    }

    @Test
    fun `chapter text keeps paragraphs and drops markup`() = withBook { file ->
        val document = assertNotNull(EpubDocument.open(file))
        val text = runBlocking { document.chapterText(0) }
        val paragraphs = text.blocks.filter { it.kind == TextKind.PARAGRAPH }.map { it.text }
        assertTrue(paragraphs.any { it == "他推开门。" })
        assertTrue(paragraphs.any { it.contains("外面下着雨") })
        assertTrue(text.blocks.none { it.text.contains("alert") }, "script content must not leak")
        document.close()
    }

    @Test
    fun `chapter beyond the spine is empty rather than throwing`() = withBook { file ->
        val document = assertNotNull(EpubDocument.open(file))
        val text = runBlocking { document.chapterText(99) }
        assertTrue(text.isEmpty)
        document.close()
    }

    @Test
    fun `rejects a file that is not an epub archive`() {
        val file = File.createTempFile("not-a-book", ".epub")
        file.writeText("plain text")
        try {
            assertNull(EpubDocument.open(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `chapter text stops where the next chapter begins`() = withBook { file ->
        val document = assertNotNull(EpubDocument.open(file))
        val first = runBlocking { document.chapterText(0) }
        assertTrue(first.blocks.none { it.text.contains("风停了") }, first.blocks.toString())
        document.close()
    }

    @Test
    fun `splits one content document at the anchors its nav names`() = withAnchoredBook { file ->
        val document = assertNotNull(EpubDocument.open(file))
        assertEquals(3, document.chapters.size)
        assertEquals(listOf("一", "二", "三"), document.chapters.map { it.title })
        assertEquals(listOf("甲"), paragraphs(document, 0))
        assertEquals(listOf("乙"), paragraphs(document, 1))
        // The last chapter runs to the end of the document, so trailing matter stays with it.
        assertEquals(listOf("丙", "尾注"), paragraphs(document, 2))
        document.close()
    }

    @Test
    fun `keeps content after the last anchor in the last chapter`() = withAnchoredBook { file ->
        val document = assertNotNull(EpubDocument.open(file))
        // The third section runs to the end of the document; nothing may be left out.
        assertTrue(paragraphs(document, 2).contains("尾注"))
        document.close()
    }

    @Test
    fun `ignores a page-list nav when building chapters`() = withAnchoredBook { file ->
        val document = assertNotNull(EpubDocument.open(file))
        // The fixture puts the page list first; its anchors must not become chapters.
        assertEquals(listOf("一", "二", "三"), document.chapters.map { it.title })
        document.close()
    }

    @Test
    fun `nested toc entries stay inside their chapter`() = withNestedBook { file ->
        // Books that repeat an end-of-chapter section list it one level down. Flattening the nav
        // used to turn it into a chapter of its own after every chapter.
        val document = assertNotNull(EpubDocument.open(file))
        assertEquals(listOf("第一章", "第二章"), document.chapters.map { it.title })
        assertEquals(listOf("小记"), document.chapters[0].sections.map { it.title })
        assertEquals(listOf("尾注"), document.chapters[1].sections.map { it.title })
        // The nested section's text belongs to the chapter above it, not to a chapter of its own.
        assertEquals(listOf("第一章", "甲", "小记", "乙"), texts(document, 0))
        assertEquals(listOf("第二章", "丙", "尾注", "丁"), texts(document, 1))
        document.close()
    }

    @Test
    fun `nested section anchors can still be jumped to`() = withNestedBook { file ->
        val document = assertNotNull(EpubDocument.open(file))
        val blocks = runBlocking { document.chapterText(0) }.blocks
        assertTrue(blocks.any { it.anchor == "x1" }, blocks.toString())
        document.close()
    }

    @Test
    fun `a flat second series folds into the chapter before it`() = withFlatSeriesBook { file ->
        // Verity lists the manuscript its protagonist reads as separate "So Be It" documents, flat
        // between the numbered chapters. Read as chapters, 25 chapters became 39 rows and every
        // tenth "chapter" was a fragment of somebody else's book.
        val document = assertNotNull(EpubDocument.open(file))
        assertEquals(listOf("第一章", "第二章", "第三章"), document.chapters.map { it.title })
        assertEquals(listOf("手稿"), document.chapters[0].sections.map { it.title })
        assertEquals(listOf("手稿"), document.chapters[1].sections.map { it.title })
        assertTrue(document.chapters[2].sections.isEmpty())
        // The fragment still reads where the author put it, at the end of its chapter.
        assertEquals(listOf("第一章", "甲", "手稿", "乙"), texts(document, 0))
        assertEquals(listOf("第二章", "丙", "手稿", "丁"), texts(document, 1))
        assertEquals(listOf("第三章", "戊"), texts(document, 2))
        document.close()
    }

    @Test
    fun `a flat section can still be jumped to`() = withFlatSeriesBook { file ->
        // The section owns a whole document, so it has no id of its own to aim at; the chapter has
        // to carry a marker or tapping it in the contents lands on the first page of the chapter.
        val document = assertNotNull(EpubDocument.open(file))
        val section = assertNotNull(document.chapters[0].sections.firstOrNull())
        val blocks = runBlocking { document.chapterText(0) }.blocks
        assertTrue(blocks.any { it.anchor == section.anchor }, blocks.toString())
        document.close()
    }

    @Test
    fun `a title that names half the book is not a section`() = withFlatBook(
        listOf(
            Triple("Chapter", "c1", "甲"),
            Triple("Chapter", "c2", "乙"),
            Triple("Chapter", "c3", "丙"),
        ),
    ) { file ->
        // The guard against over-folding: titles are meant to be repeated but rare. When one title
        // labels most of the toc it is the book's naming scheme, and folding would erase the book.
        val document = assertNotNull(EpubDocument.open(file))
        assertEquals(listOf("Chapter", "Chapter", "Chapter"), document.chapters.map { it.title })
        assertTrue(document.chapters.all { it.sections.isEmpty() })
        document.close()
    }

    private fun texts(document: EpubDocument, chapter: Int): List<String> =
        runBlocking { document.chapterText(chapter) }.blocks
            .filter { it.kind != TextKind.SEPARATOR && it.text.isNotBlank() }
            .map { it.text }

    private fun paragraphs(document: EpubDocument, chapter: Int): List<String> =
        runBlocking { document.chapterText(chapter) }.blocks
            .filter { it.kind == TextKind.PARAGRAPH }
            .map { it.text }

    @Test
    fun `keeps the chapter heading in the body`() = withBook { file ->
        // The heading used to be dropped because the chrome shows it too, which left every chapter
        // starting mid-sentence and looking like the book was never split at all.
        val document = assertNotNull(EpubDocument.open(file))
        val blocks = runBlocking { document.chapterText(0) }.blocks
        assertEquals(TextKind.HEADING, blocks.first().kind)
        assertEquals("第一章 起点", blocks.first().text)
        document.close()
    }

    @Test
    fun `resolves relative references inside nested folders`() {
        assertEquals("OEBPS/Text/ch1.xhtml", resolveEpubPath("OEBPS/content.opf", "Text/ch1.xhtml"))
        assertEquals("OEBPS/ch1.xhtml", resolveEpubPath("OEBPS/content.opf", "../OEBPS/ch1.xhtml"))
        assertEquals("OEBPS/Text/a b.xhtml", resolveEpubPath("OEBPS/content.opf", "Text/a%20b.xhtml"))
        assertEquals("OEBPS/content.opf", resolveEpubPath("OEBPS/content.opf", "#anchor"))
    }

    private fun withBook(block: (File) -> Unit) {
        val file = File.createTempFile("book", ".epub")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.entry("mimetype", "application/epub+zip")
                zip.entry("META-INF/container.xml", CONTAINER)
                zip.entry("OEBPS/content.opf", OPF)
                zip.entry("OEBPS/nav.xhtml", NAV)
                zip.entry("OEBPS/ch1.xhtml", chapter("第一章 起点", "他推开门。", "外面下着雨&nbsp;很大。"))
                zip.entry("OEBPS/ch2.xhtml", chapter("第二章 归途", "风停了。"))
            }
            block(file)
        } finally {
            file.delete()
        }
    }

    /** A book whose whole text lives in one document and whose nav splits it by anchor. */
    private fun withAnchoredBook(block: (File) -> Unit) {
        val file = File.createTempFile("anchored", ".epub")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.entry("mimetype", "application/epub+zip")
                zip.entry("META-INF/container.xml", CONTAINER)
                zip.entry("OEBPS/content.opf", ANCHORED_OPF)
                zip.entry("OEBPS/nav.xhtml", ANCHORED_NAV)
                zip.entry("OEBPS/ch.xhtml", ANCHORED_CHAPTER)
            }
            block(file)
        } finally {
            file.delete()
        }
    }

    /** Same container, but the nav nests a recurring section under every chapter. */
    private fun withNestedBook(block: (File) -> Unit) {
        val file = File.createTempFile("nested", ".epub")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.entry("mimetype", "application/epub+zip")
                zip.entry("META-INF/container.xml", CONTAINER)
                zip.entry("OEBPS/content.opf", ANCHORED_OPF)
                zip.entry("OEBPS/nav.xhtml", NESTED_NAV)
                zip.entry("OEBPS/ch.xhtml", NESTED_CHAPTER)
            }
            block(file)
        } finally {
            file.delete()
        }
    }

    /** Three chapters with a two-part manuscript listed flat between them, the Verity layout. */
    private fun withFlatSeriesBook(block: (File) -> Unit) = withFlatBook(
        listOf(
            Triple("第一章", "c1", "甲"),
            Triple("手稿", "m1", "乙"),
            Triple("第二章", "c2", "丙"),
            Triple("手稿", "m2", "丁"),
            Triple("第三章", "c3", "戊"),
        ),
        block,
    )

    /** A book whose nav is one flat level: every entry is `title` in a document of its own. */
    private fun withFlatBook(entries: List<Triple<String, String, String>>, block: (File) -> Unit) {
        val file = File.createTempFile("flat", ".epub")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.entry("mimetype", "application/epub+zip")
                zip.entry("META-INF/container.xml", CONTAINER)
                zip.entry("OEBPS/content.opf", flatOpf(entries.map { it.second }))
                zip.entry("OEBPS/nav.xhtml", flatNav(entries.map { it.first to it.second }))
                for (entry in entries) {
                    zip.entry("OEBPS/${entry.second}.xhtml", chapter(entry.first, entry.third))
                }
            }
            block(file)
        } finally {
            file.delete()
        }
    }

    private fun flatOpf(ids: List<String>) = """
        <?xml version="1.0" encoding="utf-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>连载</dc:title></metadata>
          <manifest>
            <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
            ${ids.joinToString("") { """<item id="$it" href="$it.xhtml" media-type="application/xhtml+xml"/>""" }}
          </manifest>
          <spine>${ids.joinToString("") { """<itemref idref="$it"/>""" }}</spine>
        </package>
    """.trimIndent()

    private fun flatNav(entries: List<Pair<String, String>>) = """
        <?xml version="1.0" encoding="utf-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
        <body><nav epub:type="toc"><ol>
          ${entries.joinToString("") { (title, stem) -> """<li><a href="$stem.xhtml">$title</a></li>""" }}
        </ol></nav></body>
        </html>
    """.trimIndent()

    private fun ZipOutputStream.entry(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun chapter(heading: String, vararg paragraphs: String) = """
        <?xml version="1.0" encoding="utf-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
        <head><title>$heading</title><script>alert('x')</script></head>
        <body><h1>$heading</h1>${paragraphs.joinToString("") { "<p>$it</p>" }}</body>
        </html>
    """.trimIndent()

    private companion object {
        val CONTAINER = """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
        """.trimIndent()

        val OPF = """
            <?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>测试书</dc:title>
                <dc:creator>作者</dc:creator>
              </metadata>
              <manifest>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                <item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="c1"/>
                <itemref idref="c2"/>
              </spine>
            </package>
        """.trimIndent()

        val NAV = """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
            <body>
              <nav epub:type="toc">
                <ol>
                  <li><a href="ch1.xhtml">第一章 起点</a></li>
                  <li><a href="ch2.xhtml">第二章 归途</a></li>
                </ol>
              </nav>
            </body>
            </html>
        """.trimIndent()

        val ANCHORED_OPF = """
            <?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>合集</dc:title>
              </metadata>
              <manifest>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="c" href="ch.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine>
                <itemref idref="c"/>
              </spine>
            </package>
        """.trimIndent()

        val ANCHORED_NAV = """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
            <body>
              <nav epub:type="page-list">
                <ol>
                  <li><a href="ch.xhtml#p1">12</a></li>
                  <li><a href="ch.xhtml#p2">13</a></li>
                </ol>
              </nav>
              <nav epub:type="toc">
                <ol>
                  <li><a href="ch.xhtml#s1">一</a></li>
                  <li><a href="ch.xhtml#s2">二</a></li>
                  <li><a href="ch.xhtml#s3">三</a></li>
                </ol>
              </nav>
            </body>
            </html>
        """.trimIndent()

        val ANCHORED_CHAPTER = """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
            <head><title>合集</title></head>
            <body>
              <h2 id="s1">一</h2><p>甲</p>
              <h2 id="s2">二</h2><p>乙</p>
              <h2 id="s3">三</h2><p>丙</p><p>尾注</p>
            </body>
            </html>
        """.trimIndent()

        val NESTED_NAV = """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
            <body>
              <nav epub:type="toc">
                <ol>
                  <li>
                    <a href="ch.xhtml#s1">第一章</a>
                    <ol><li><a href="ch.xhtml#x1">小记</a></li></ol>
                  </li>
                  <li>
                    <a href="ch.xhtml#s2">第二章</a>
                    <ol><li><a href="ch.xhtml#x2">尾注</a></li></ol>
                  </li>
                </ol>
              </nav>
            </body>
            </html>
        """.trimIndent()

        val NESTED_CHAPTER = """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
            <head><title>合集</title></head>
            <body>
              <h2 id="s1">第一章</h2><p>甲</p>
              <h3 id="x1">小记</h3><p>乙</p>
              <h2 id="s2">第二章</h2><p>丙</p>
              <h3 id="x2">尾注</h3><p>丁</p>
            </body>
            </html>
        """.trimIndent()
    }
}
