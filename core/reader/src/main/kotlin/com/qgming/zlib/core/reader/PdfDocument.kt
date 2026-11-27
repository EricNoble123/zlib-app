package com.qgming.zlib.core.reader

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A PDF rendered page by page with the platform renderer.
 *
 * Rendering is serialised because [PdfRenderer] is not thread safe, and each page is capped by
 * [MAX_PIXELS] so a poster-sized page cannot exhaust the heap.
 */
class PdfDocument private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    override val title: String,
) : PageDocument {
    override val format: ReaderFormat = ReaderFormat.PDF
    override val pageCount: Int = renderer.pageCount
    override val chapters: List<ReaderChapter> = (0 until pageCount).map { ReaderChapter(it, "") }

    private val lock = Mutex()

    override suspend fun renderPage(index: Int, widthPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (widthPx <= 0 || index !in 0 until pageCount) return@withLock null
            val page = runCatching { renderer.openPage(index) }.getOrNull() ?: return@withLock null
            try {
                val pageWidth = page.width.coerceAtLeast(1)
                val pageHeight = page.height.coerceAtLeast(1)
                val width = widthPx
                val height = (width.toLong() * pageHeight / pageWidth).toInt().coerceAtLeast(1)
                val scaled = scaleToFit(width, height) ?: return@withLock null
                val bitmap = Bitmap.createBitmap(scaled.first, scaled.second, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            } finally {
                runCatching { page.close() }
            }
        }
    }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { descriptor.close() }
    }

    companion object {
        private const val MAX_PIXELS = 12_000_000

        fun scaleToFit(width: Int, height: Int): Pair<Int, Int>? {
            if (width <= 0 || height <= 0) return null
            val pixels = width.toLong() * height
            if (pixels <= MAX_PIXELS) return width to height
            val factor = kotlin.math.sqrt(MAX_PIXELS.toDouble() / pixels)
            val scaledWidth = (width * factor).toInt().coerceAtLeast(1)
            val scaledHeight = (height * factor).toInt().coerceAtLeast(1)
            return scaledWidth to scaledHeight
        }

        fun open(file: File): PdfDocument? {
            if (!file.isFile || file.length() == 0L) return null
            val descriptor = runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }
                .getOrNull() ?: return null
            val renderer = runCatching { PdfRenderer(descriptor) }.getOrNull() ?: run {
                runCatching { descriptor.close() }
                return null
            }
            if (runCatching { renderer.pageCount }.getOrDefault(0) <= 0) {
                runCatching { renderer.close() }
                runCatching { descriptor.close() }
                return null
            }
            return PdfDocument(descriptor, renderer, file.nameWithoutExtension)
        }
    }
}
