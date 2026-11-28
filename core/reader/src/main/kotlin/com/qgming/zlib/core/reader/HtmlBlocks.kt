package com.qgming.zlib.core.reader

import java.io.StringReader
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

/**
 * Turns one EPUB/TXT content document into display blocks.
 *
 * Only text is ever extracted: no scripts run, no styles apply, no remote resource is fetched. The
 * SAX pass is preferred because EPUB content must be well-formed XHTML; a small tag stripper keeps
 * real-world files readable when it is not.
 */
internal object HtmlBlocks {
    private const val MAX_BLOCKS = 20_000

    private val SCRIPT_OR_STYLE = Regex("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>")
    private val NAMED_ENTITY = Regex("&([A-Za-z][A-Za-z0-9]{1,31});")
    private val COMMENTS = Regex("(?s)<!--.*?-->")
    private val PROCESSING = Regex("(?s)<\\?.*?\\?>")
    private val ATTRIBUTE_ANCHOR = Regex("""\bid\s*=\s*["']([^"']{1,512})["']""", RegexOption.IGNORE_CASE)
    private val ATTRIBUTE_NAME = Regex("""\bname\s*=\s*["']([^"']{1,512})["']""", RegexOption.IGNORE_CASE)

    private val SKIP = setOf("script", "style", "head", "title", "svg")
    private val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val BLOCKS = setOf(
        "p", "div", "section", "article", "pre", "dd", "dt", "figcaption",
        "table", "tr", "td", "th", "body", "html",
    )

    fun parse(source: String): List<TextBlock> {
        val cleaned = prepare(source)
        val parsed = runCatching { parseXml(cleaned) }.getOrNull()
        return parsed?.takeIf { it.isNotEmpty() } ?: stripTags(cleaned)
    }

    private fun prepare(source: String): String = decodeEntities(
        SCRIPT_OR_STYLE.replace(COMMENTS.replace(PROCESSING.replace(source, " "), " "), " "),
    )

    /** Replaces named entities so the XML parser never stops on an undeclared one. */
    private fun decodeEntities(text: String): String {
        if ('&' !in text) return text
        return NAMED_ENTITY.replace(text) { match ->
            NAMED[match.groupValues[1]] ?: NAMED[match.groupValues[1].lowercase()] ?: ""
        }
    }

    private fun parseXml(source: String): List<TextBlock> {
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
            // XHTML carries a DOCTYPE; it is kept but never resolved, so no DTD is fetched.
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }
        val reader = factory.newSAXParser().xmlReader
        val handler = BlockHandler()
        reader.contentHandler = handler
        reader.entityResolver = org.xml.sax.EntityResolver { _, _ -> InputSource(StringReader("")) }
        reader.errorHandler = SilentErrors
        reader.parse(InputSource(StringReader(source)))
        return handler.finish()
    }

    private object SilentErrors : org.xml.sax.ErrorHandler {
        override fun warning(exception: SAXParseException) = Unit
        override fun error(exception: SAXParseException) = Unit
        override fun fatalError(exception: SAXParseException) = Unit
    }

    private class BlockHandler : DefaultHandler() {
        private val blocks = mutableListOf<TextBlock>()
        private val buffer = StringBuilder()
        private var heading = 0
        private var quotes = 0
        private var lists = 0
        private var skipped = 0

        /**
         * Anchor introduced by the element that is about to start a block.
         *
         * Only taken when the buffer is still blank: chapter anchors sit on `<h1 id>`, on a wrapping
         * `<div id>` or on an empty `<a id/>`, while a `<span id="page12">` in the middle of a
         * paragraph marks a print page break and must not cut the sentence in two.
         */
        private var pendingAnchor: String? = null

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            val name = (localName ?: qName).orEmpty().lowercase()
            if (name.isEmpty()) return
            if (name in SKIP) {
                skipped++
                return
            }
            if (skipped > 0) return
            val anchor = attributes.anchorOf(name)
            if (anchor != null && buffer.isBlank()) pendingAnchor = anchor
            when {
                name in HEADINGS -> {
                    flush()
                    heading = name[1].digitToInt()
                }
                name == "blockquote" -> {
                    flush()
                    quotes++
                }
                name == "ul" || name == "ol" -> lists++
                name == "li" -> flush()
                name == "br" -> flush()
                name == "hr" -> {
                    flush()
                    add(TextKind.SEPARATOR, "")
                }
                name in BLOCKS -> flush()
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = (localName ?: qName).orEmpty().lowercase()
            if (name.isEmpty()) return
            if (name in SKIP) {
                if (skipped > 0) skipped--
                return
            }
            if (skipped > 0) return
            when {
                name in HEADINGS -> {
                    flush()
                    heading = 0
                }
                name == "blockquote" -> {
                    flush()
                    if (quotes > 0) quotes--
                }
                name == "ul" || name == "ol" -> if (lists > 0) lists--
                name == "li" || name in BLOCKS -> flush()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (skipped > 0) return
            buffer.append(ch, start, length)
        }

        private fun flush() {
            val text = collapse(buffer.toString())
            buffer.setLength(0)
            if (text.isEmpty()) return
            val kind = when {
                heading > 0 -> TextKind.HEADING
                quotes > 0 -> TextKind.QUOTE
                lists > 0 -> TextKind.BULLET
                else -> TextKind.PARAGRAPH
            }
            add(kind, text)
        }

        private fun add(kind: TextKind, text: String) {
            if (blocks.size >= MAX_BLOCKS) return
            blocks += TextBlock(kind, text, pendingAnchor)
            // Consumed by the block that starts here; a following block has no anchor of its own.
            pendingAnchor = null
        }

        fun finish(): List<TextBlock> {
            flush()
            return blocks
        }
    }

    /** Last-resort path for content that is not well-formed XML; headings are still recognised. */
    private fun stripTags(source: String): List<TextBlock> {
        val blocks = mutableListOf<TextBlock>()
        val buffer = StringBuilder()
        var heading = false
        var pendingAnchor: String? = null
        fun flush() {
            val text = collapse(buffer.toString())
            buffer.setLength(0)
            if (text.isEmpty() || blocks.size >= MAX_BLOCKS) return
            blocks += TextBlock(if (heading) TextKind.HEADING else TextKind.PARAGRAPH, text, pendingAnchor)
            pendingAnchor = null
        }
        var index = 0
        while (index < source.length) {
            if (source[index] == '<') {
                val end = source.indexOf('>', index + 1)
                if (end < 0) break
                val tag = source.substring(index + 1, end).trim()
                val closing = tag.startsWith("/")
                val name = tag.trimStart('/').substringBefore(' ').substringBefore('/').lowercase()
                val isHeading = name.length == 2 && name[0] == 'h' && name[1] in '1'..'6'
                if (!closing) {
                    val anchor = ATTRIBUTE_ANCHOR.find(tag)?.groupValues?.get(1)
                        ?: if (name == "a") ATTRIBUTE_NAME.find(tag)?.groupValues?.get(1) else null
                    if (!anchor.isNullOrBlank() && buffer.isBlank()) pendingAnchor = anchor
                }
                when {
                    isHeading && !closing -> {
                        flush()
                        heading = true
                    }
                    isHeading && closing -> {
                        flush()
                        heading = false
                    }
                    name in BLOCKS || name == "br" || name == "li" || name == "blockquote" -> flush()
                }
                index = end + 1
                continue
            }
            buffer.append(source[index])
            index++
        }
        flush()
        return blocks
    }

    /**
     * Collapses whitespace while telling a line break in the source apart from a real space.
     *
     * XHTML is usually hand-formatted, so a newline between two CJK characters is layout noise and
     * must not become a space. A space the author actually typed is content: dropping it turned
     * "第一章 两个爸爸" into "第一章两个爸爸", which then disagreed with the same title in the toc.
     */
    private fun collapse(raw: String): String {
        if (raw.isEmpty()) return ""
        val builder = StringBuilder(raw.length)
        var pendingSpace = false
        var pendingBreak = false
        for (ch in raw) {
            if (ch.isWhitespace()) {
                pendingSpace = true
                if (ch == '\n' || ch == '\r') pendingBreak = true
                continue
            }
            if (pendingSpace && builder.isNotEmpty()) {
                val previous = builder[builder.length - 1]
                if (!pendingBreak || needsSpace(previous, ch)) builder.append(' ')
            }
            pendingSpace = false
            pendingBreak = false
            builder.append(ch)
        }
        return builder.toString().trim()
    }

    private fun needsSpace(previous: Char, next: Char): Boolean =
        !(previous.code >= 0x2E80 && next.code >= 0x2E80)

    /** `id` on any element, plus legacy `<a name>`; empty values are not usable anchors. */
    private fun Attributes?.anchorOf(element: String): String? {
        if (this == null) return null
        for (index in 0 until length) {
            val key = getLocalName(index)?.ifEmpty { null } ?: getQName(index)
            val wanted = key.equals("id", ignoreCase = true) ||
                (element == "a" && key.equals("name", ignoreCase = true))
            if (!wanted) continue
            val value = getValue(index)?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }

    private val NAMED = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to " ", "ensp" to " ", "emsp" to " ", "thinsp" to " ", "shy" to "",
        "mdash" to "—", "ndash" to "–", "hellip" to "…", "middot" to "·", "bull" to "•",
        "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘", "rsquo" to "’",
        "laquo" to "«", "raquo" to "»", "lsaquo" to "‹", "rsaquo" to "›",
        "copy" to "©", "reg" to "®", "trade" to "™", "sect" to "§", "para" to "¶",
        "deg" to "°", "plusmn" to "±", "times" to "×", "divide" to "÷",
        "frac12" to "½", "frac14" to "¼", "frac34" to "¾", "sup2" to "²", "sup3" to "³",
        "dagger" to "†", "Dagger" to "‡", "permil" to "‰", "prime" to "′", "Prime" to "″",
        "euro" to "€", "pound" to "£", "yen" to "¥", "cent" to "¢",
        "le" to "≤", "ge" to "≥", "ne" to "≠", "asymp" to "≈", "infin" to "∞",
        "rarr" to "→", "larr" to "←", "uarr" to "↑", "darr" to "↓", "harr" to "↔",
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "pi" to "π",
        "sigma" to "σ", "omega" to "ω", "mu" to "μ", "lambda" to "λ",
    )
}
