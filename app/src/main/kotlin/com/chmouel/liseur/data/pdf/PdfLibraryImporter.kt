// FORK(gjianbo/liseur): imports a picked PDF into private storage and the shelf.
package com.chmouel.liseur.data.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface PdfImportResult {
    data class Added(val bookId: String) : PdfImportResult

    data class Existing(val bookId: String) : PdfImportResult

    data class Rejected(val reason: PdfRejectReason) : PdfImportResult

    data object Failed : PdfImportResult
}

/**
 * Copies a picked PDF into `filesDir/pdf/books/<sha256>.pdf`, validates it with
 * the platform renderer, reads the outline and document info already in the
 * file, renders the first page as cover, and registers it on the shelf.
 */
class PdfLibraryImporter(
    context: Context,
    private val dao: PdfBookDao,
    private val bridge: PdfShelfBridge,
    private val awaitCleanup: suspend (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val booksDirectory = File(File(appContext.filesDir, "pdf"), "books")
    private val coversDirectory = File(File(appContext.filesDir, "pdf"), "covers")

    suspend fun import(uri: Uri): PdfImportResult = withContext(Dispatchers.IO) {
        val displayName = displayName(uri) ?: "untitled.pdf"
        val title = displayName.removeSuffixIgnoreCase(".pdf").ifBlank { "PDF" }
        val input = appContext.contentResolver.openInputStream(uri)
            ?: return@withContext PdfImportResult.Failed
        input.use { importStream(it, title, null, register = true) }
    }

    /**
     * Imports the file a catalog download landed in `booksDir`. The shelf row
     * is left to the caller, which attaches the catalog identity before the
     * file first shows up in the library.
     */
    suspend fun importDownloaded(file: File, title: String, author: String?): PdfImportResult =
        withContext(Dispatchers.IO) {
            val input = runCatching { file.inputStream() }.getOrNull()
                ?: return@withContext PdfImportResult.Failed
            input.use {
                importStream(it, title.ifBlank { "PDF" }, author, register = false)
            }
        }

    private suspend fun importStream(
        source: InputStream,
        title: String,
        fallbackAuthor: String?,
        register: Boolean,
    ): PdfImportResult {
        val temporary = File(appContext.cacheDir, "pdf-import-${System.nanoTime()}.tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            source.use { input ->
                FileOutputStream(temporary).use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        digest.update(buffer, 0, read)
                        sink.write(buffer, 0, read)
                    }
                }
            }
            if (temporary.length() == 0L) return PdfImportResult.Failed
            val bookId = digest.digest().joinToString("") { "%02x".format(it) }

            awaitCleanup(PdfShelfBridge.urlFor(bookId))
            val existing = dao.book(bookId)
            if (existing != null && File(existing.filePath).isFile) {
                if (register) bridge.register(existing)
                return PdfImportResult.Existing(bookId)
            }

            // Validate with the platform renderer before anything reaches the shelf.
            val pageCount = when (val probe = probe(temporary)) {
                is Probe.Failed -> return PdfImportResult.Rejected(probe.reason)
                is Probe.Ok -> probe.pageCount
            }

            if (!booksDirectory.isDirectory && !booksDirectory.mkdirs()) return PdfImportResult.Failed
            val target = File(booksDirectory, "$bookId.pdf")
            if (target.exists()) target.delete()
            if (!temporary.renameTo(target)) {
                // Different filesystem: copy then.
                temporary.copyTo(target, overwrite = true)
                temporary.delete()
            }

            val readResult = runCatching { PdfOutlineReader.read(target) }.getOrElse { PdfReadResult() }
            val outlineJson = PdfOutlineCodec.encode(readResult.outline)
            val author = readResult.info.author?.let(::cleanAuthor) ?: fallbackAuthor?.let(::cleanAuthor)

            val coverFile = File(coversDirectory, "$bookId.png")
            val coverOk = if (!coversDirectory.isDirectory && !coversDirectory.mkdirs()) {
                false
            } else {
                renderCover(target, coverFile)
            }

            val entity = PdfBookEntity(
                bookId = bookId,
                filePath = target.absolutePath,
                title = title,
                author = author,
                pageCount = pageCount,
                coverPath = coverFile.absolutePath.takeIf { coverOk },
                outlineJson = outlineJson,
                outlineParsed = true,
                importedAt = System.currentTimeMillis(),
            )
            dao.upsertBook(entity)
            if (register) bridge.register(entity)
            return PdfImportResult.Added(bookId)
        } catch (_: Throwable) {
            return PdfImportResult.Failed
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    /** Removes everything the reader owns for these shelf URLs. */
    suspend fun forgetBooks(urls: List<String>) = withContext(Dispatchers.IO) {
        urls.forEach { url ->
            val bookId = PdfShelfBridge.bookIdOf(url) ?: return@forEach
            // Only BookRemoval owns the shelf. Never delete a newly re-imported shelf row here.
            val entity = dao.removeBook(bookId) ?: return@forEach
            File(entity.filePath).delete()
            entity.coverPath?.let { File(it).delete() }
        }
    }

    private sealed interface Probe {
        data class Ok(val pageCount: Int) : Probe

        data class Failed(val reason: PdfRejectReason) : Probe
    }

    private fun probe(file: File): Probe {
        var descriptor: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        return try {
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(descriptor)
            val pages = renderer.pageCount
            if (pages <= 0) Probe.Failed(PdfRejectReason.CORRUPT) else Probe.Ok(pages)
        } catch (_: SecurityException) {
            Probe.Failed(PdfRejectReason.ENCRYPTED)
        } catch (_: Throwable) {
            Probe.Failed(PdfRejectReason.CORRUPT)
        } finally {
            runCatching { renderer?.close() }
            runCatching { descriptor?.close() }
        }
    }

    private fun renderCover(source: File, cover: File): Boolean {
        var descriptor: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        var bitmap: Bitmap? = null
        return try {
            descriptor = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(descriptor)
            if (renderer.pageCount <= 0) return false
            val page = renderer.openPage(0)
            try {
                val width = 400
                val height = (width * page.height.toFloat() / page.width.coerceAtLeast(1)).toInt()
                    .coerceIn(1, 4096)
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                val scale = width / page.width.toFloat()
                val matrix = Matrix().apply { postScale(scale, scale) }
                page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            } finally {
                page.close()
            }
            FileOutputStream(cover).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { bitmap?.recycle() }
            runCatching { renderer?.close() }
            runCatching { descriptor?.close() }
        }
    }

    private fun displayName(uri: Uri): String? =
        runCatching {
            appContext.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()

    private fun cleanAuthor(raw: String): String? {
        val cleaned = raw.replace(Regex("[\\u0000-\\u001F\\u007F\\uFFFD]"), " ").replace(Regex("\\s+"), " ").trim()
        return cleaned.takeIf { it.isNotEmpty() && it.length <= 120 }
    }
}

private fun String.removeSuffixIgnoreCase(suffix: String): String =
    if (endsWith(suffix, ignoreCase = true)) dropLast(suffix.length) else this

/** True when the picked content starts with the PDF signature. */
suspend fun looksLikePdf(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val header = ByteArray(5)
            var read = 0
            while (read < 5) {
                val n = stream.read(header, read, 5 - read)
                if (n <= 0) break
                read += n
            }
            read == 5 && String(header, Charsets.US_ASCII) == "%PDF-"
        } == true
    }.getOrDefault(false)
}
