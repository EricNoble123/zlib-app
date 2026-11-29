package com.qgming.zlib.core.reader

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/**
 * An EPUB opened straight from the private copy of a downloaded file.
 *
 * Chapters follow the book's own table of contents, not the spine. A great many EPUBs — especially
 * conversions of multi-volume sets — put many chapters inside a single content document and let the
 * nav point at them with `chapter.xhtml#c3`. Reading the spine alone then yields "chapters" that
 * are whole books, which reads as one continuous run of text that never reaches a chapter end.
 *
 * The package documents are read up front; chapter text is extracted on demand, so opening a large
 * book stays fast and memory bounded.
 */
class EpubDocument private constructor(
    private val archive: ZipFile,
    override val title: String,
    private val spine: List<String>,
    private val refs: List<ChapterRef>,
) : TextDocument {
    override val format: ReaderFormat = ReaderFormat.EPUB
    override val chapters: List<ReaderChapter> =
        refs.mapIndexed { index, ref -> ReaderChapter(index, ref.title, ref.sections) }

    private val lock = Mutex()

    // Turning from one chapter to the next often stays inside the same content document, and a
    // jump back to the previous chapter does too; one cached parse spares re-reading a 2 MB file.
    private var cachedPath: String? = null
    private var cachedBlocks: List<TextBlock>? = null

    override suspend fun chapterText(index: Int): ChapterText = withContext(Dispatchers.IO) {
        lock.withLock {
            val ref = refs.getOrNull(index) ?: return@withLock ChapterText()
            val startIndex = spine.indexOf(ref.startPath)
            if (startIndex < 0) return@withLock ChapterText()
            val stop = ref.stop
            val stopIndex = stop?.let { spine.indexOf(it.path) }?.takeIf { it >= startIndex }
            val lastIndex = stopIndex ?: spine.lastIndex

            val blocks = mutableListOf<TextBlock>()
            var bytes = 0L
            var truncated = false
            for (fileIndex in startIndex..lastIndex) {
                val boundary = if (fileIndex == stopIndex) stop else null
                // A stop without an anchor means the whole next file belongs to the next chapter;
                // inside the chapter's own file it means "up to the end of this file".
                if (boundary != null && boundary.anchor == null && fileIndex != startIndex) break
                val path = spine[fileIndex]
                val entry = archive.getEntry(path)
                if (entry == null || entry.isDirectory) continue
                if (entry.size > MAX_CHAPTER_BYTES) {
                    truncated = true
                    continue
                }
                val parsed = blocksOf(path) ?: continue
                var part = slice(
                    blocks = parsed,
                    from = if (fileIndex == startIndex) ref.startAnchor else null,
                    to = boundary?.anchor,
                )
                // A section that owns a whole document has no id to jump to, so the first block of
                // that document is stamped with its marker; the contents entry then still lands on
                // the right page instead of falling back to the start of the chapter.
                val mark = SECTION_MARK + path
                if (part.isNotEmpty() && ref.sections.any { it.anchor == mark }) {
                    part = part.toMutableList().also { it[0] = it[0].copy(anchor = mark) }
                }
                blocks += part
                bytes += entry.size.coerceAtLeast(0L)
                if (bytes >= MAX_CHAPTER_BYTES) {
                    truncated = true
                    break
                }
            }

            ChapterText(blocks = TextBlocks.splitOversized(blocks), truncated = truncated)
        }
    }

    override fun close() {
        runCatching { archive.close() }
    }

    private fun blocksOf(path: String): List<TextBlock>? {
        if (path == cachedPath) return cachedBlocks
        val bytes = readEntry(path, MAX_CHAPTER_BYTES.toInt()) ?: return null
        val blocks = HtmlBlocks.parse(XmlText.decode(bytes))
        if (bytes.size <= MAX_CACHE_BYTES) {
            cachedPath = path
            cachedBlocks = blocks
        }
        return blocks
    }

    /** Blocks of one document between two anchors; a missing anchor falls back to the file edge. */
    private fun slice(blocks: List<TextBlock>, from: String?, to: String?): List<TextBlock> {
        if (blocks.isEmpty()) return emptyList()
        val start = if (from == null) 0 else blocks.indexOfFirst { it.anchor == from }.takeIf { it >= 0 } ?: 0
        if (to == null) return blocks.subList(start, blocks.size)
        var end = blocks.size
        for (position in start until blocks.size) {
            if (blocks[position].anchor == to) {
                end = position
                break
            }
        }
        return if (end <= start) emptyList() else blocks.subList(start, end)
    }

    private fun readEntry(path: String, limit: Int): ByteArray? {
        val entry = archive.getEntry(path) ?: return null
        if (entry.isDirectory) return null
        if (entry.size > limit) return null
        return runCatching {
            archive.getInputStream(entry).use { input ->
                val output = ByteArrayOutputStream(minOf(entry.size.coerceAtLeast(0L), 256L * 1024).toInt())
                val buffer = ByteArray(32 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > limit) return null
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            }
        }.getOrNull()
    }

    companion object {
        private const val MAX_ENTRIES = 20_000
        private const val MAX_PACKAGE_BYTES = 2 * 1024 * 1024
        private const val MAX_CHAPTER_BYTES = 8L * 1024 * 1024
        private const val MAX_CACHE_BYTES = 2 * 1024 * 1024
        private const val CONTAINER_PATH = "META-INF/container.xml"

        /** Marks the block a whole-document section starts on; no xml id can contain a control char. */
        private const val SECTION_MARK = "\u0001sec:"
        private val WHITESPACE = Regex("\\s+")

        /** Returns null when the file is not a readable EPUB rather than throwing at the UI. */
        fun open(file: File): EpubDocument? {
            if (!file.isFile || file.length() == 0L) return null
            val archive = runCatching { ZipFile(file) }.getOrNull() ?: return null
            return try {
                if (archive.size() > MAX_ENTRIES) {
                    archive.close()
                    return null
                }
                val reader = PackageReader(archive)
                val packagePath = reader.packagePath() ?: run {
                    archive.close()
                    return null
                }
                val packageBytes = reader.bytes(packagePath, MAX_PACKAGE_BYTES) ?: run {
                    archive.close()
                    return null
                }
                val packageInfo = reader.readPackage(packageBytes, packagePath)
                val spine = packageInfo.spine.mapNotNull { ref ->
                    val item = packageInfo.manifest[ref] ?: return@mapNotNull null
                    item.path.takeIf { it.isNotBlank() }
                }.distinct()
                if (spine.isEmpty()) {
                    archive.close()
                    return null
                }
                EpubDocument(
                    archive = archive,
                    title = packageInfo.title.ifBlank { file.nameWithoutExtension },
                    spine = spine,
                    refs = chapterRefs(spine, reader.toc(packageInfo)),
                )
            } catch (_: IOException) {
                runCatching { archive.close() }
                null
            } catch (_: RuntimeException) {
                runCatching { archive.close() }
                null
            }
        }

        /**
         * Turns the table of contents into chapter ranges.
         *
         * Every chapter starts where the next chapter starts, so the ranges are contiguous by
         * construction and no text can fall between two chapters. Entries that point outside the
         * spine or run backwards are dropped rather than allowed to produce an empty range.
         *
         * The nav is a tree, not a list: a chapter may own nested entries (an end-of-chapter
         * summary listed one level down, for instance). Only the shallowest level that holds a
         * real run of entries defines chapters; everything deeper is kept as a [ReaderSection] of
         * the chapter above it. Flattening the tree instead turned one recurring subsection into a
         * "chapter" of its own after every single chapter.
         *
         * A tree is not the only way a book pages its second series, though: some list those
         * documents flat, shoulder to shoulder with the numbered chapters. Those are recognised by
         * a title that keeps repeating and are left in the text where the author put them, without
         * a row of their own in the contents.
         */
        private fun chapterRefs(spine: List<String>, toc: List<TocEntry>): List<ChapterRef> {
            val spineIndex = HashMap<String, Int>(spine.size * 2)
            spine.forEachIndexed { index, path -> spineIndex.putIfAbsent(path, index) }

            val usable = ArrayList<TocEntry>(toc.size)
            var last = -1
            for (entry in toc) {
                val index = spineIndex[entry.path] ?: continue
                if (index < last) continue
                val previous = usable.lastOrNull()
                if (previous != null && previous.path == entry.path && previous.anchor == entry.anchor) continue
                usable += entry
                last = index
            }

            // A toc that names one file once cannot describe the book's structure; the spine is
            // then the better answer, and its titles come from the same toc.
            if (usable.size < 2) {
                val titles = HashMap<String, String>()
                for (entry in toc) titles.putIfAbsent(entry.path, entry.title)
                return spine.mapIndexed { index, path ->
                    ChapterRef(
                        startPath = path,
                        startAnchor = null,
                        stop = spine.getOrNull(index + 1)?.let { Stop(it, null) },
                        title = titles[path].orEmpty(),
                    )
                }
            }

            // Chapter level = shallowest depth that still describes several chapters. A depth that
            // carries a single entry is a stray label, not a level.
            val counts = usable.groupingBy { it.depth }.eachCount()
            val base = usable.map { it.depth }.distinct().sorted()
                .firstOrNull { (counts[it] ?: 0) >= 2 }
            val atBase = base?.let { depth -> usable.filter { it.depth == depth } }
                ?.takeIf { it.size >= 2 }
                ?: usable

            // Not every book nests its second series. Verity prints the manuscript its protagonist
            // reads as ten separately titled "So Be It" documents, listed flat between the numbered
            // chapters: 25 chapters become 39 rows, ten of which are not chapters at all. A title
            // that repeats, while naming no more than half of the rows, is that second series.
            val repeated = repeatedTitles(atBase)

            // Walk the toc in reading order: every entry at chapter level opens a chapter, every
            // deeper entry — and every repeat of a recurring title — belongs to the chapter above.
            val chapterEntries = ArrayList<TocEntry>(atBase.size)
            val chapterSections = ArrayList<MutableList<ReaderSection>>(atBase.size)
            var chapterDepth = -1
            var cursor = 0
            for (entry in usable) {
                if (cursor < atBase.size && entry === atBase[cursor]) {
                    cursor++
                    if (chapterEntries.isEmpty() || normalizeTitle(entry.title) !in repeated) {
                        chapterEntries.add(entry)
                        chapterSections.add(mutableListOf())
                        chapterDepth = entry.depth
                    }
                    // A repeat of the second series opens nothing. Its text stays where the book
                    // put it — inside the range of the chapter above — but it does not become a
                    // row in the contents, so a 25-chapter book lists 25 chapters, not 39.
                } else if (chapterEntries.isNotEmpty() && entry.depth > chapterDepth) {
                    addSection(chapterSections[chapterSections.size - 1], entry)
                }
            }

            if (chapterEntries.isEmpty()) {
                return spine.mapIndexed { index, path ->
                    ChapterRef(
                        startPath = path,
                        startAnchor = null,
                        stop = spine.getOrNull(index + 1)?.let { Stop(it, null) },
                        title = "",
                    )
                }
            }

            return chapterEntries.mapIndexed { index, entry ->
                ChapterRef(
                    startPath = entry.path,
                    startAnchor = entry.anchor,
                    stop = chapterEntries.getOrNull(index + 1)?.let { Stop(it.path, it.anchor) },
                    title = entry.title,
                    sections = chapterSections[index],
                )
            }
        }

        /** Titles that name a recurring section rather than a chapter: repeated, but a minority. */
        private fun repeatedTitles(entries: List<TocEntry>): Set<String> {
            if (entries.size < 3) return emptySet()
            val limit = entries.size / 2
            return entries.groupingBy { normalizeTitle(it.title) }.eachCount()
                .filter { (title, count) -> title.isNotEmpty() && count >= 2 && count <= limit }
                .keys
        }

        private fun normalizeTitle(title: String): String =
            title.trim().lowercase().replace(WHITESPACE, " ")

        private fun addSection(target: MutableList<ReaderSection>, entry: TocEntry) {
            val anchor = entry.anchor ?: SECTION_MARK + entry.path
            val last = target.lastOrNull()
            if (last != null && last.title == entry.title && last.anchor == anchor) return
            target += ReaderSection(entry.title, anchor)
        }

        private class PackageReader(private val archive: ZipFile) {
            private val entries: Map<String, ZipEntry> = buildMap {
                val iterator = archive.entries()
                while (iterator.hasMoreElements()) {
                    val entry = iterator.nextElement()
                    if (!entry.isDirectory && entry.name.length <= 4096) put(entry.name, entry)
                }
            }

            fun bytes(path: String, limit: Int): ByteArray? {
                val entry = entries[path] ?: return null
                if (entry.size > limit) return null
                return runCatching {
                    archive.getInputStream(entry).use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > limit) return null
                            output.write(buffer, 0, read)
                        }
                        output.toByteArray()
                    }
                }.getOrNull()
            }

            fun packagePath(): String? {
                val container = bytes(CONTAINER_PATH, MAX_PACKAGE_BYTES) ?: return null
                val handler = ContainerHandler()
                runCatching { XmlText.parse(container, handler) }
                return handler.rootfiles
                    .sortedBy { it.second != "application/oebps-package+xml" }
                    .firstNotNullOfOrNull { (path, _) -> resolveEpubPath(null, path)?.takeIf(entries::containsKey) }
            }

            fun readPackage(source: ByteArray, packagePath: String): PackageInfo {
                val handler = PackageHandler()
                runCatching { XmlText.parse(source, handler) }
                val manifest = handler.items.mapNotNull { item ->
                    // Manifest hrefs are relative to the OPF file, not to the archive root.
                    val path = resolveEpubPath(packagePath, item.href) ?: return@mapNotNull null
                    item.id to ManifestItem(path, item.properties)
                }.toMap()
                return PackageInfo(handler.title, manifest, handler.spine, handler.tocId)
            }

            /** Table-of-contents entries in reading order, anchors included. */
            fun toc(info: PackageInfo): List<TocEntry> {
                val tocPath = info.tocId?.let { id -> info.manifest[id]?.path }
                    ?: info.manifest.values.firstOrNull { "nav" in it.properties }?.path
                    ?: return emptyList()
                val source = bytes(tocPath, MAX_PACKAGE_BYTES) ?: return emptyList()
                val handler = TocHandler()
                runCatching { XmlText.parse(source, handler) }
                val result = ArrayList<TocEntry>(handler.entries.size)
                for (entry in handler.entries) {
                    if (entry.title.isBlank()) continue
                    val path = resolveEpubPath(tocPath, entry.href) ?: continue
                    if (path !in entries) continue
                    val anchor = entry.href.substringAfter('#', "").takeIf { it.isNotBlank() }?.let(::decodePercent)
                    result += TocEntry(path, anchor, entry.title, entry.depth)
                }
                return result
            }
        }

        private data class ManifestItem(val path: String, val properties: Set<String>)

        private data class PackageInfo(
            val title: String,
            val manifest: Map<String, ManifestItem>,
            val spine: List<String>,
            val tocId: String?,
        )

        private class ContainerHandler : DefaultHandler() {
            val rootfiles = mutableListOf<Pair<String, String>>()

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                if (!"rootfile".equals(localName ?: qName, ignoreCase = true)) return
                val path = attributes.attribute("full-path") ?: return
                rootfiles += path to (attributes.attribute("media-type") ?: "")
            }
        }

        private class PackageHandler : DefaultHandler() {
            var title: String = ""
            var tocId: String? = null
            val items = mutableListOf<Item>()
            val spine = mutableListOf<String>()
            private val text = StringBuilder()
            private var inTitle = false

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                when ((localName ?: qName).orEmpty().lowercase()) {
                    "spine" -> tocId = attributes.attribute("toc")
                    "item" -> {
                        val id = attributes.attribute("id") ?: return
                        val href = attributes.attribute("href") ?: return
                        items += Item(id, href, attributes.attribute("properties").orEmpty().split(' ').filter { it.isNotBlank() }.toSet())
                    }
                    "itemref" -> attributes.attribute("idref")?.let { spine += it }
                    "title" -> if (uri == DC_NAMESPACE) {
                        inTitle = true
                        text.setLength(0)
                    }
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inTitle) text.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                if (inTitle && "title".equals(localName ?: qName, ignoreCase = true)) {
                    title = text.toString().trim()
                    inTitle = false
                }
            }
        }

        private data class Item(val id: String, val href: String, val properties: Set<String>)

        private class TocHandler : DefaultHandler() {
            val entries = mutableListOf<RawTocEntry>()
            private val text = StringBuilder()
            private var href: String? = null
            private var collecting = false
            private var pendingLabel: String? = null
            private var pendingDepth = 0

            private var navDepth = 0
            private var inTocNav = false
            // EPUB3 nests with <ol>, EPUB2 NCX with <navPoint>; both carry the same structure and
            // both were being flattened into a single list before.
            private var listDepth = 0
            private var navPointDepth = 0

            private fun depthNow(): Int = when {
                navPointDepth > 0 -> navPointDepth - 1
                else -> (listDepth - 1).coerceAtLeast(0)
            }

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                when ((localName ?: qName).orEmpty().lowercase()) {
                    "nav" -> {
                        if (navDepth == 0) listDepth = 0
                        navDepth++
                        // EPUB3 may ship a page-list or landmarks nav next to the toc; only the toc
                        // describes chapters, the others would invent hundreds of fake ones.
                        val type = attributes.attribute("type").orEmpty()
                        val role = attributes.attribute("role").orEmpty()
                        inTocNav = type.isBlank() || type.split(' ', '\t').any { it.equals("toc", true) } ||
                            role.split(' ', '\t').any { it.equals("doc-toc", true) }
                    }
                    "ol", "ul" -> if (navDepth > 0) listDepth++
                    "navmap" -> navPointDepth = 0
                    "navpoint" -> navPointDepth++
                    "a" -> {
                        href = attributes.attribute("href")
                        collecting = navDepth == 0 || inTocNav
                        text.setLength(0)
                    }
                    "text" -> {
                        collecting = true
                        pendingDepth = depthNow()
                        text.setLength(0)
                    }
                    "content" -> {
                        val src = attributes.attribute("src")
                        val label = pendingLabel
                        if (src != null && label != null) {
                            entries += RawTocEntry(src, label, pendingDepth)
                            pendingLabel = null
                        }
                    }
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (collecting) text.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                when ((localName ?: qName).orEmpty().lowercase()) {
                    "nav" -> {
                        if (navDepth > 0) navDepth--
                        if (navDepth == 0) {
                            inTocNav = false
                            listDepth = 0
                        }
                    }
                    "ol", "ul" -> if (navDepth > 0 && listDepth > 0) listDepth--
                    "navpoint" -> if (navPointDepth > 0) navPointDepth--
                    "a" -> {
                        if (collecting) {
                            href?.let { entries += RawTocEntry(it, text.toString().trim(), depthNow()) }
                        }
                        collecting = false
                        href = null
                    }
                    "text" -> if (collecting) {
                        pendingLabel = text.toString().trim()
                        collecting = false
                    }
                }
            }
        }

        private data class RawTocEntry(val href: String, val title: String, val depth: Int)

        private const val DC_NAMESPACE = "http://purl.org/dc/elements/1.1/"
    }
}

/** One chapter: starts at an anchor and ends where the next chapter starts. */
private data class ChapterRef(
    val startPath: String,
    val startAnchor: String?,
    /** Exclusive boundary; null means the rest of the book belongs to this chapter. */
    val stop: Stop?,
    val title: String,
    /** Nested toc entries inside this chapter, in reading order. */
    val sections: List<ReaderSection> = emptyList(),
)

private data class Stop(val path: String, val anchor: String?)

/** One table-of-contents entry; [anchor] is set when it points inside a content document. */
private data class TocEntry(val path: String, val anchor: String?, val title: String, val depth: Int = 0)

private fun Attributes?.attribute(name: String): String? {
    if (this == null) return null
    for (index in 0 until length) {
        val key = getLocalName(index)?.ifEmpty { null } ?: getQName(index)
        if (key.equals(name, ignoreCase = true)) return getValue(index)
    }
    return null
}

/** Resolves a relative EPUB reference into a zip entry name. */
internal fun resolveEpubPath(base: String?, href: String): String? {
    val raw = href.substringBefore('#').trim()
    if (raw.isEmpty()) return base?.substringBefore('#')
    if (raw.startsWith("/")) return raw.trimStart('/')
    val segments = base?.substringBeforeLast('/', "")?.split('/')?.filter { it.isNotEmpty() }?.toMutableList()
        ?: mutableListOf()
    for (part in decodePercent(raw).split('/')) {
        when (part) {
            "", "." -> Unit
            ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.size - 1)
            else -> segments += part
        }
    }
    return segments.joinToString("/").trimStart('/')
}

internal fun decodePercent(value: String): String =
    if ('%' !in value) value else runCatching {
        java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(value)
