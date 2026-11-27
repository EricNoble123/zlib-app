package com.qgming.zlib.core.reader

import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.EntityResolver
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

/** Shared XML plumbing for EPUB packages and content documents. */
internal object XmlText {
    private val ENCODING = Regex("""encoding\s*=\s*["']([A-Za-z0-9._-]+)["']""")
    private val GB18030: Charset = runCatching { Charset.forName("GB18030") }.getOrDefault(Charsets.UTF_8)

    /**
     * Decodes a document by BOM, then declared encoding, then strict UTF-8 with a GB18030 fallback.
     * Nothing is guessed beyond those steps, so a mislabeled file reads as mojibake instead of
     * silently losing characters.
     */
    fun decode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val (charset, offset) = when {
            bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
                Charsets.UTF_8 to 3
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                Charsets.UTF_16LE to 2
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                Charsets.UTF_16BE to 2
            else -> declared(bytes) to 0
        }
        return String(bytes, offset, bytes.size - offset, charset)
    }

    /** Strict UTF-8 first: a valid UTF-8 document must never be read as GB18030. */
    private fun declared(bytes: ByteArray): Charset {
        val head = String(bytes, 0, minOf(bytes.size, 256), Charsets.ISO_8859_1)
        ENCODING.find(head)?.groupValues?.get(1)?.let { name ->
            val charset = runCatching { Charset.forName(name) }.getOrNull()
            if (charset != null) return charset
        }
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes))
            Charsets.UTF_8
        } catch (_: CharacterCodingException) {
            GB18030
        }
    }

    fun parse(source: String, handler: DefaultHandler) {
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }
        val reader = factory.newSAXParser().xmlReader
        reader.contentHandler = handler
        // A local document may declare a DTD; it is never fetched.
        reader.entityResolver = EntityResolver { _, _ -> InputSource(StringReader("")) }
        reader.errorHandler = LenientErrors
        // Some exports start with a newline or a stray BOM; an XML declaration must come first.
        reader.parse(InputSource(StringReader(source.trimStart('\uFEFF', ' ', '\t', '\r', '\n'))))
    }

    fun parse(bytes: ByteArray, handler: DefaultHandler) = parse(decode(bytes), handler)

    private object LenientErrors : ErrorHandler {
        override fun warning(exception: SAXParseException) = Unit
        override fun error(exception: SAXParseException) = Unit
        override fun fatalError(exception: SAXParseException) = Unit
    }
}
