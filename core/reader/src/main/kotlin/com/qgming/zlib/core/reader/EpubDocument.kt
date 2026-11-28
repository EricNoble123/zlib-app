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
 * Only the package documents (container/OPF/NCX or nav) are read up front; each chapter is
 * extracted when it is displayed, so opening a large book is fast and memory stays bounded.
 */
class EpubDocument private constructor(
    private val archive: ZipFile,
    override val title: String,
    private val spine: List<SpineItem>,
) : TextDocument {
    override val format: ReaderFormat = ReaderFormat.EPUB
    override val chapters: List<ReaderChapter> =
        spine.mapIndexed { index, item -> ReaderChapter(index, item.title) }

    private val lock = Mutex()

    override suspend fun chapterText(index: Int): ChapterText = withContext(Dispatchers.IO) {
        lock.withLock {
            val item = spine.getOrNull(index) ?: return@withLock ChapterText()
            val bytes = readEntry(item.path, MAX_CHAPTER_BYTES) ?: return@withLock ChapterText()
            val blocks = HtmlBlocks.parse(XmlText.decode(bytes))
            val heading = item.title.trim()
            ChapterText(
                blocks = TextBlocks.splitOversized(
                    if (heading.isEmpty() || blocks.firstOrNull()?.text?.trim() != heading) blocks else blocks.drop(1),
                ),
                truncated = bytes.size >= MAX_CHAPTER_BYTES,
            )
        }
    }

    override fun close() {
        runCatching { archive.close() }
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

    private data class SpineItem(val path: String, val title: String)

    companion object {
        private const val MAX_ENTRIES = 20_000
        private const val MAX_PACKAGE_BYTES = 2 * 1024 * 1024
        private const val MAX_CHAPTER_BYTES = 8 * 1024 * 1024
        private const val CONTAINER_PATH = "META-INF/container.xml"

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
                    if (item.path.isBlank()) return@mapNotNull null
                    SpineItem(item.path, "")
                }
                if (spine.isEmpty()) {
                    archive.close()
                    return null
                }
                val titles = reader.titles(packagePath, packageInfo)
                EpubDocument(
                    archive = archive,
                    title = packageInfo.title.ifBlank { file.nameWithoutExtension },
                    spine = spine.map { item -> item.copy(title = titles[item.path].orEmpty()) },
                )
            } catch (_: IOException) {
                runCatching { archive.close() }
                null
            } catch (_: RuntimeException) {
                runCatching { archive.close() }
                null
            }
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

            fun titles(packagePath: String, info: PackageInfo): Map<String, String> {
                val tocPath = info.tocId?.let { id -> info.manifest[id]?.path }
                    ?: info.manifest.values.firstOrNull { "nav" in it.properties }?.path
                    ?: return emptyMap()
                val source = bytes(tocPath, MAX_PACKAGE_BYTES) ?: return emptyMap()
                val handler = TocHandler()
                runCatching { XmlText.parse(source, handler) }
                val result = LinkedHashMap<String, String>(handler.entries.size)
                for ((href, title) in handler.entries) {
                    if (title.isBlank()) continue
                    val path = resolveEpubPath(tocPath, href) ?: continue
                    if (path !in entries) continue
                    result.putIfAbsent(path, title)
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
            val entries = mutableListOf<Pair<String, String>>()
            private val text = StringBuilder()
            private var href: String? = null
            private var collecting = false
            private var pendingLabel: String? = null

            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                when ((localName ?: qName).orEmpty().lowercase()) {
                    "a" -> {
                        href = attributes.attribute("href")
                        collecting = true
                        text.setLength(0)
                    }
                    "text" -> {
                        collecting = true
                        text.setLength(0)
                    }
                    "content" -> {
                        val src = attributes.attribute("src")
                        val label = pendingLabel
                        if (src != null && label != null) {
                            entries += src to label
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
                    "a" -> {
                        if (collecting) {
                            href?.let { entries += it to text.toString().trim() }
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

        private const val DC_NAMESPACE = "http://purl.org/dc/elements/1.1/"
    }
}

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

