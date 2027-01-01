// FORK(gjianbo/liseur): projects PDF progress onto the upstream shelf row.
package com.chmouel.liseur.data.pdf

import androidx.room.withTransaction
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.ReadingProgress
import com.chmouel.liseur.domain.FinishedOverride
import com.chmouel.liseur.domain.ReadingStatus
import com.chmouel.liseur.domain.readingStatusFor

/** Match the scrubber. Zoom and pan change the saved viewport, never the page number. */
internal fun pdfProgression(page: Int, pageCount: Int): Double = when {
    pageCount <= 0 -> 0.0
    pageCount == 1 -> 1.0
    else -> page.coerceIn(0, pageCount - 1).toDouble() / (pageCount - 1)
}

/**
 * Writes a PDF position onto the shelf row that represents the book, so the
 * shelf shows a fraction, a status and a "last read" time. The exact place
 * lives in `pdf_progress` and is read only by the PDF reader. Mirrors
 * [com.chmouel.liseur.data.markdown.MdShelfProjection.project].
 */
internal object PdfProgressProjection {

    suspend fun project(
        library: LiseurDatabase,
        bookId: String,
        progression: Double,
        at: Long,
        onlyIfNewer: Boolean = false,
    ) {
        val fraction = progression.coerceIn(0.0, 1.0)
        library.withTransaction {
            val url = PdfShelfBridge.urlFor(bookId)
            val bookDao = library.bookDao()
            val book = bookDao.getByUrl(url) ?: return@withTransaction
            val progressDao = library.readingProgressDao()
            val current = progressDao.get(url)
            if (onlyIfNewer && current?.readAt?.let { it >= at } == true) return@withTransaction
            val override = FinishedOverride.fromStored(current?.finishedOverride)
            val status = readingStatusFor(fraction, override)
            progressDao.upsert(
                (current ?: ReadingProgress(url, "{}", null, updatedAt = at)).copy(
                    totalProgression = fraction,
                    updatedAt = maxOf(current?.updatedAt ?: at, at),
                    readAt = at,
                    peakProgression = maxOf(current?.peakProgression ?: 0.0, fraction),
                ),
            )
            if (override == FinishedOverride.NONE && !book.finished &&
                status == ReadingStatus.FINISHED
            ) {
                bookDao.setFinishedAt(url, at)
            }
        }
    }
}
