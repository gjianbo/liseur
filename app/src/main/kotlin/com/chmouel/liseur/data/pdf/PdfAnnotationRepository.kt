// FORK(gjianbo/liseur): highlights and notes for the native PDF reader.
package com.chmouel.liseur.data.pdf

import kotlinx.coroutines.flow.Flow

/**
 * Highlights and notes anchored to a PDF page by normalized rectangles. They
 * stay local to `pdfbooks.db`; EPUB sync/backup deliberately does not see them.
 */
class PdfAnnotationRepository(private val dao: PdfBookDao) {

    companion object {
        const val KIND_HIGHLIGHT = "HIGHLIGHT"
        const val KIND_NOTE = "NOTE"
    }

    fun annotations(bookId: String): Flow<List<PdfAnnotationEntity>> = dao.annotations(bookId)

    suspend fun allOnce(bookId: String): List<PdfAnnotationEntity> = dao.allAnnotations(bookId)

    suspend fun saveHighlight(
        bookId: String,
        page: Int,
        rects: List<FloatArray>,
        selectedText: String,
        color: Int,
        now: Long = System.currentTimeMillis(),
    ): Long =
        dao.insertAnnotation(
            PdfAnnotationEntity(
                bookId = bookId,
                page = page,
                kind = KIND_HIGHLIGHT,
                rectsJson = PdfRectsCodec.encode(rects),
                selectedText = selectedText,
                note = "",
                color = color,
                createdAt = now,
                updatedAt = now,
            ),
        )

    suspend fun saveNote(
        bookId: String,
        page: Int,
        rects: List<FloatArray>,
        selectedText: String,
        note: String,
        color: Int,
        now: Long = System.currentTimeMillis(),
    ): Long =
        dao.insertAnnotation(
            PdfAnnotationEntity(
                bookId = bookId,
                page = page,
                kind = KIND_NOTE,
                rectsJson = PdfRectsCodec.encode(rects),
                selectedText = selectedText,
                note = note,
                color = color,
                createdAt = now,
                updatedAt = now,
            ),
        )

    suspend fun updateNote(id: Long, note: String, color: Int) {
        val existing = dao.annotation(id) ?: return
        dao.updateAnnotation(
            existing.copy(
                kind = if (note.isBlank()) KIND_HIGHLIGHT else KIND_NOTE,
                note = note,
                color = color,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun updateColor(id: Long, color: Int) {
        val existing = dao.annotation(id) ?: return
        dao.updateAnnotation(existing.copy(color = color, updatedAt = System.currentTimeMillis()))
    }

    suspend fun delete(id: Long) = dao.deleteAnnotation(id)
}
