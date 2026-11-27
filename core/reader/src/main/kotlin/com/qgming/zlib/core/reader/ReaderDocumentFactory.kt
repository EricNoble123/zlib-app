package com.qgming.zlib.core.reader

import android.content.ContentResolver
import android.content.Context
import com.qgming.zlib.core.common.AppError
import com.qgming.zlib.core.common.AppResult
import com.qgming.zlib.core.model.LocalFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Opens a downloaded document for the built-in reader.
 *
 * The SAF stream is copied into a private cache first: EPUB needs random access and PdfRenderer
 * needs a seekable descriptor, and neither can be guaranteed on a provider-owned file. The copy is
 * keyed by identity so reopening the same file is instant, and only a bounded number are kept.
 */
class ReaderDocumentFactory(context: Context, cacheDirectory: File) {
    private val resolver: ContentResolver = context.applicationContext.contentResolver
    private val directory = File(cacheDirectory, "reader")

    suspend fun open(file: LocalFile): AppResult<ReaderDocument> = withContext(Dispatchers.IO) {
        val format = ReaderFormat.of(file.extension)
            ?: return@withContext AppResult.Failure(
                AppError.Unsupported("Reader cannot display .${file.extension}"),
            )
        try {
            val copy = prepareCopy(file) ?: return@withContext AppResult.Failure(
                AppError.Storage(IOException("Local file is unavailable")),
            )
            val document = when (format) {
                ReaderFormat.EPUB -> EpubDocument.open(copy)?.let { OwnedTextDocument(it) }
                ReaderFormat.TXT -> TxtDocument.open(copy)?.let { OwnedTextDocument(it) }
                ReaderFormat.PDF -> PdfDocument.open(copy)?.let { OwnedPageDocument(it) }
            }
            if (document == null) {
                copy.delete()
                return@withContext AppResult.Failure(AppError.Parse("The document could not be opened"))
            }
            prune(keep = copy)
            AppResult.Success(document)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AppResult.Failure(AppError.Storage(error))
        }
    }

    /** Returns a private copy of the source file, reusing an existing one when it still matches. */
    private suspend fun prepareCopy(file: LocalFile): File? {
        if (file.sizeBytes != null && file.sizeBytes !in 1..MAX_BYTES) return null
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Reader cache unavailable")
        val target = File(directory, "${key(file)}.${file.extension.lowercase()}")
        if (target.isFile && (file.sizeBytes == null || target.length() == file.sizeBytes)) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        val temporary = File.createTempFile("open-", ".part", directory)
        try {
            val uri = android.net.Uri.parse(file.uri)
            val input: InputStream = resolver.openInputStream(uri)
                ?: throw IOException("Local file is unavailable")
            input.use { source ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = source.read(buffer)
                        if (read < 0) break
                        copied += read
                        if (copied > MAX_BYTES) throw IOException("Document exceeds the reader limit")
                        output.write(buffer, 0, read)
                    }
                    if (file.sizeBytes != null && copied != file.sizeBytes) {
                        throw IOException("Local file changed while opening")
                    }
                }
            }
            if (!temporary.renameTo(target)) {
                if (target.isFile) temporary.delete() else throw IOException("Reader cache is not writable")
            }
            return target
        } catch (cancelled: CancellationException) {
            temporary.delete()
            throw cancelled
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    private fun key(file: LocalFile): String {
        val value = "${file.uri}|${file.sizeBytes ?: 0}|${file.modifiedAt}"
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun prune(keep: File) {
        val files = directory.listFiles()?.filter { it.isFile && it != keep }.orEmpty()
        if (files.size < MAX_CACHED) return
        files.sortedByDescending { it.lastModified() }.drop(MAX_CACHED - 1).forEach { it.delete() }
    }

    /** The private copy stays cached after closing; [prune] keeps only the most recent ones. */
    private class OwnedTextDocument(private val delegate: TextDocument) : TextDocument by delegate {
        override fun close() {
            runCatching { delegate.close() }
        }
    }

    private class OwnedPageDocument(private val delegate: PageDocument) : PageDocument by delegate {
        override fun close() {
            runCatching { delegate.close() }
        }
    }

    private companion object {
        const val MAX_BYTES = 512L * 1024 * 1024
        const val MAX_CACHED = 4
    }
}
