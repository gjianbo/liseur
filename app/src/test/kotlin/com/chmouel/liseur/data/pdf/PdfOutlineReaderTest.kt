package com.chmouel.liseur.data.pdf

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfOutlineReaderTest {

    @Test
    fun readsClassicOutlineAndMetadata() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("pdf/classic_outline.pdf").readBytes()
        val result = PdfOutlineReader.read(bytes)
        assertEquals(3, result.pageCount)
        assertEquals("Ada", result.info.author)
        assertEquals(2, result.outline.size)
        assertEquals("第一章 开始", result.outline[0].title)
        assertEquals(1, result.outline[0].pageIndex)
        assertEquals(1, result.outline[0].depth)
        assertEquals("第二章 继续", result.outline[1].title)
        assertEquals(2, result.outline[1].pageIndex)
    }

    @Test
    fun readsOutlineAcrossLargeSparseGap() {
        val original = javaClass.classLoader!!.getResourceAsStream("pdf/classic_outline.pdf")
            .use { it.readBytes().toString(Charsets.ISO_8859_1) }
        val xref = original.indexOf("xref\n")
        val offset = 512L * 1024 * 1024 - 2 // Split the xref keyword across windows.
        val file = File.createTempFile("large-outline", ".pdf")
        try {
            RandomAccessFile(file, "rw").use { out ->
                out.writeBytes(original.substring(0, xref))
                out.seek(offset)
                out.writeBytes(original.substring(xref).replace("startxref\n$xref", "startxref\n$offset"))
            }
            val result = PdfOutlineReader.read(file)
            assertEquals(3, result.pageCount)
            assertEquals(listOf(1, 2), result.outline.map { it.pageIndex })
            assertEquals("Ada", result.info.author)
        } finally {
            file.delete()
        }
    }

    @Test
    fun noOutlineIsEmptyNotAnError() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("pdf/plain.pdf").readBytes()
        val result = PdfOutlineReader.read(bytes)
        assertEquals(1, result.pageCount)
        assertTrue(result.outline.isEmpty())
        assertFalse(result.encrypted)
    }

    @Test
    fun garbageDoesNotThrow() {
        val result = PdfOutlineReader.read("not a pdf at all".toByteArray())
        assertTrue(result.outline.isEmpty())
    }

    /**
     * Opt-in check against real books: set PDF_REAL_FIXTURES to a path-separated
     * list of `name=count` pairs, e.g. `book1.pdf=64:book2.pdf=113:scan.pdf=0`.
     */
    @Test
    fun readsRealBooksWhenProvided() {
        val spec = System.getenv("PDF_REAL_FIXTURES") ?: return
        spec.split(File.pathSeparator).filter { it.isNotBlank() }.forEach { pair ->
            val split = pair.lastIndexOf('=')
            if (split <= 0) return@forEach
            val file = File(pair.substring(0, split))
            val expected = pair.substring(split + 1).toInt()
            if (!file.isFile) return@forEach
            val result = PdfOutlineReader.read(file)
            assertEquals("outline count for ${file.name}", expected, result.outline.size)
            assertTrue("page count for ${file.name}", result.pageCount > 0)
        }
    }
}
