// FORK(gjianbo/liseur): projects PDF progress onto the upstream shelf row.
package com.chmouel.liseur.data.pdf

import androidx.room.withTransaction
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.ReadingProgress
import com.chmouel.liseur.domain.FinishedOverride
import com.chmouel.liseur.domain.ReadingStatus
import com.chmouel.liseur.domain.readingStatusFor
import org.json.JSONObject

/** Match the scrubber. Zoom and pan change the saved viewport, never the page number. */
internal fun pdfProgression(page: Int, pageCount: Int): Double = when {
    pageCount <= 0 -> 0.0
    pageCount == 1 -> 1.0
    else -> page.coerceIn(0, pageCount - 1).toDouble() / (pageCount - 1)
}

data class PdfLocator(val page: Int, val pageCount: Int, val offsetFraction: Double)

internal fun encodePdfLocator(page: Int, pageCount: Int, offsetFraction: Double): String =
    JSONObject()
        .put("format", "liseur-pdf")
        .put("version", 1)
        .put("page", page)
        .put("pageCount", pageCount)
        .put("offset", offsetFraction)
        .toString()

internal fun decodePdfLocator(locatorJson: String?): PdfLocator? {
    if (locatorJson.isNullOrBlank()) return null
    return runCatching {
        val obj = JSONObject(locatorJson)
        if (obj.optString("format") != "liseur-pdf") return null
        val pageCount = obj.optInt("pageCount", 0)
        val page = obj.optInt("page", 0)
        if (page < 0) return null
        PdfLocator(
            page = page,
            pageCount = pageCount,
            offsetFraction = obj.optDouble("offset", 0.0).coerceIn(0.0, 1.0),
        )
    }.getOrNull()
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
        page: Int,
        pageCount: Int,
        offsetFraction: Double,
        at: Long,
        onlyIfNewer: Boolean = false,
        localWrite: Boolean = true,
    ) {
        val fraction = pdfProgression(page, pageCount).coerceIn(0.0, 1.0)
        val locator = encodePdfLocator(page, pageCount, offsetFraction)
        library.withTransaction {
            val url = PdfShelfBridge.urlFor(bookId)
            val bookDao = library.bookDao()
            val book = bookDao.getByUrl(url) ?: return@withTransaction
            val progressDao = library.readingProgressDao()
            val current = progressDao.get(url)
            if (onlyIfNewer && current?.readAt?.let { it >= at } == true) return@withTransaction
            val override = FinishedOverride.fromStored(current?.finishedOverride)
            val status = readingStatusFor(fraction, override)
            // A page turned in the PDF reader is a local move: it has to bump
            // the revision the sync engine reads as "this device has unsent
            // reading", exactly as recordLocal does for the EPUB reader. A
            // position mirrored from another device was already written by
            // applyPeerPull and must not be marked local again.
            val samePosition = current != null &&
                current.locatorJson == locator && current.totalProgression == fraction
            progressDao.upsert(
                (current ?: ReadingProgress(url, locator, null, updatedAt = at)).copy(
                    locatorJson = locator,
                    totalProgression = fraction,
                    updatedAt = maxOf(current?.updatedAt ?: at, at),
                    readAt = at,
                    peakProgression = maxOf(current?.peakProgression ?: 0.0, fraction),
                    localRevision = if (localWrite) (current?.localRevision ?: 0) + 1 else (current?.localRevision ?: 0),
                    positionRevision = if (localWrite) (current?.positionRevision ?: 0) + 1 else (current?.positionRevision ?: 0),
                    lastMoveRevision = if (localWrite) {
                        if (samePosition) current?.lastMoveRevision ?: current?.positionRevision else null
                    } else {
                        current?.lastMoveRevision
                    },
                    remotePullFrom = if (localWrite) null else current?.remotePullFrom,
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
