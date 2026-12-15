package com.chmouel.liseur.data.markdown

import android.content.Context
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Writes a Markdown book as an EPUB, so the EPUB reader's narration can read it.
 *
 * The narration is Readium's `TtsNavigator`, which reads a publication and cuts
 * its spine into sentences. Teaching it about `md_chapter` was tried and given
 * up (ADR 85); packaging the book as the thing it already reads works instead
 * (ADR 86), and leaves every part of the narration — service, notification,
 * Bluetooth keys, checkpoints — shared.
 *
 * The package is a cache, not a copy of the book: `md_chapter` holds the
 * chapters, and this file only exists so Readium can walk them.
 */
internal class MdPublication(private val context: Context) {

    private val directory get() = File(context.cacheDir, "md-narration")

    /**
     * The package for [book], written once per import.
     *
     * Named after the import, so a re-imported book never reads a stale
     * package, and written to a temporary file first, so a killed write leaves
     * the old package rather than half a book.
     *
     * Null when there is nothing to read, or nothing could be written.
     */
    suspend fun packageOf(book: MdBook, chapters: List<MdChapter>): File? = withContext(Dispatchers.IO) {
        if (chapters.isEmpty()) return@withContext null
        // Two taps on Read aloud, or the voice sheet and the menu, can ask at
        // the same moment; without this they would write the same temporary
        // file at once and leave neither a package nor a clean failure.
        writeLock.withLock {
            val target = File(directory, "${book.bookId}-${book.importedAt}-$FORMAT.epub")
            if (target.isFile) return@withLock target
            if (!directory.isDirectory && !directory.mkdirs()) return@withLock null
            val temporary = File(directory, "${target.name}.tmp")
            try {
                write(temporary, book, chapters.sortedBy { it.orderSort })
                if (temporary.renameTo(target)) target else null
            } catch (_: Exception) {
                null
            } finally {
                if (temporary.exists()) temporary.delete()
            }
        }
    }

    /** Drops every package for a book, when the book itself goes. */
    fun forget(bookId: String) {
        directory.listFiles()
            ?.filter { it.name.startsWith("$bookId-") }
            ?.forEach { it.delete() }
    }

    private fun write(target: File, book: MdBook, chapters: List<MdChapter>) {
        ZipOutputStream(target.outputStream()).use { zip ->
            val mimetype = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            // Stored, and first: a reflowable EPUB is identified by this entry
            // being uncompressed, and Readium refuses one where it is deflated.
            zip.setMethod(ZipOutputStream.STORED)
            zip.putNextEntry(
                ZipEntry("mimetype").apply {
                    size = mimetype.size.toLong()
                    compressedSize = mimetype.size.toLong()
                    crc = CRC32().apply { update(mimetype) }.value
                },
            )
            zip.write(mimetype)
            zip.closeEntry()
            zip.setMethod(ZipOutputStream.DEFLATED)
            fun put(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put("META-INF/container.xml", CONTAINER)
            put("OEBPS/content.opf", packageDocument(book, chapters))
            chapters.forEach { chapter ->
                put("OEBPS/${chapter.chapterId}.xhtml", chapterDocument(chapter))
            }
        }
    }

    private fun packageDocument(book: MdBook, chapters: List<MdChapter>): String {
        // The language decides how sentences are cut and which voice is
        // offered, so it is guessed from the prose rather than left to `und`.
        val language = MdLanguage.guess(chapters.joinToString(" ") { it.markdown.take(2000) })
        val manifest = chapters.joinToString("\n") {
            """    <item id="${it.chapterId}" href="${it.chapterId}.xhtml" media-type="application/xhtml+xml"/>"""
        }
        val spine = chapters.joinToString("\n") {
            """    <itemref idref="${it.chapterId}"/>"""
        }
        return """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id" xml:lang="${language ?: "und"}">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">urn:liseur:md:${book.bookId}</dc:identifier>
    <dc:title>${escape(book.title)}</dc:title>
    <dc:language>${language ?: "und"}</dc:language>
    <meta property="dcterms:modified">1970-01-01T00:00:00Z</meta>
  </metadata>
  <manifest>
$manifest
  </manifest>
  <spine>
$spine
  </spine>
</package>
"""
    }

    /**
     * `md_chapter.html` is a fragment; a resource has to be a document.
     *
     * The body keeps the reader's own `main` wrapper, because Readium names a
     * sentence's place with a CSS selector over this document and the page
     * that has to land on it is the reader's, where the fragment sits inside
     * `body > main#md-content`. Packaging it bare put every selector one level
     * off, so a spoken sentence could only be found by its words — the first
     * time they appeared, when they appeared more than once.
     */
    private fun chapterDocument(chapter: MdChapter): String = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
  <head><title>${escape(chapter.title)}</title></head>
  <body><main id="md-content">${chapter.html}</main></body>
</html>
"""

    private companion object {
        /** Bumped when the package's shape changes, so a cached old one is not read. */
        const val FORMAT = 2

        /** Serializes packaging: a half-written package is worse than no package. */
        val writeLock = Mutex()

        const val CONTAINER = """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
"""

        fun escape(text: String): String = text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
    }
}
