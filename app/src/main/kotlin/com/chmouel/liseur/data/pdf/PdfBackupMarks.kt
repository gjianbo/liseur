// FORK(gjianbo/liseur): PDF marks in the annotation backup file.
package com.chmouel.liseur.data.pdf

import com.chmouel.liseur.data.db.AnnotationKind
import com.chmouel.liseur.data.db.BookAnnotation
import org.json.JSONArray
import org.json.JSONObject

/**
 * One PDF highlight, note or bookmark as it travels in `annotations.json`.
 *
 * The backup format is the EPUB one ([BookAnnotation]); the PDF geometry
 * (page, normalized rectangles, ARGB colour) rides inside the locator as a
 * Readium-shaped object, so the shared decoder still accepts it as a locator
 * while the PDF reader can rebuild its own row from it.
 */
internal data class PdfBackupMark(
    val kind: String,
    val page: Int,
    val rectsJson: String,
    val color: Int,
    val text: String,
    val note: String,
    val offsetFraction: Double,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * A PDF reading position in the backup's position file.
 *
 * `reading_progress.locator_json` holds the reader's own `liseur-pdf` object,
 * which Readium cannot parse and the position backup therefore could not
 * carry. For the backup it is rewritten as a Readium-shaped locator with the
 * exact page in its `pdf` member; on restore it is turned back into the
 * canonical `liseur-pdf` locator before anything is written.
 */
internal object PdfBackupPositions {
    private const val HREF = "liseur-pdf://position"
    private const val TYPE = "application/pdf"

    fun fromStored(storedLocatorJson: String): String? =
        decodePdfLocator(storedLocatorJson)?.let(::encode)

    fun encode(locator: PdfLocator): String =
        JSONObject()
            .put("href", HREF)
            .put("type", TYPE)
            .put(
                "locations",
                JSONObject()
                    .put("position", locator.page + 1)
                    .put("progression", locator.offsetFraction.coerceIn(0.0, 1.0)),
            )
            .put(
                "pdf",
                JSONObject()
                    .put("v", 1)
                    .put("page", locator.page)
                    .put("pageCount", locator.pageCount)
                    .put("offset", locator.offsetFraction.coerceIn(0.0, 1.0)),
            )
            .toString()

    fun decode(locatorJson: String?): PdfLocator? {
        decodePdfLocator(locatorJson)?.let { return it }
        if (locatorJson.isNullOrBlank()) return null
        val root = runCatching { JSONObject(locatorJson) }.getOrNull() ?: return null
        if (root.optString("href") != HREF) return null
        val pdf = root.optJSONObject("pdf") ?: return null
        val page = pdf.optInt("page", -1)
        if (page < 0) return null
        val offset = pdf.optDouble("offset", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
        return PdfLocator(page, pdf.optInt("pageCount", 0), offset)
    }
}

internal object PdfBackupMarks {
    private const val HREF = "liseur-pdf://mark"
    private const val TYPE = "application/pdf"

    fun encodeAnnotation(bookId: String, annotation: PdfAnnotationEntity): BookAnnotation =
        encode(
            bookId,
            "pdfnote-${annotation.id}",
            PdfBackupMark(
                kind = annotation.kind,
                page = annotation.page,
                rectsJson = annotation.rectsJson,
                color = annotation.color,
                text = annotation.selectedText,
                note = annotation.note,
                offsetFraction = 0.0,
                createdAt = annotation.createdAt,
                updatedAt = annotation.updatedAt,
            ),
        )

    fun encodeBookmark(bookId: String, bookmark: PdfBookmarkEntity): BookAnnotation =
        encode(
            bookId,
            "pdfbm-${bookmark.id}",
            PdfBackupMark(
                kind = AnnotationKind.BOOKMARK.name,
                page = bookmark.page,
                rectsJson = "",
                color = 0,
                text = bookmark.title,
                note = "",
                offsetFraction = bookmark.offsetFraction,
                createdAt = bookmark.createdAt,
                updatedAt = bookmark.createdAt,
            ),
        )

    fun encode(bookId: String, id: String, mark: PdfBackupMark): BookAnnotation {
        val locator = JSONObject()
            .put("href", HREF)
            .put("type", TYPE)
            .put("locations", JSONObject().put("position", mark.page + 1).put("progression", mark.offsetFraction.coerceIn(0.0, 1.0)))
            .put(
                "pdf",
                JSONObject()
                    .put("v", 1)
                    .put("page", mark.page)
                    .put("color", mark.color)
                    .also { pdf ->
                        if (mark.kind != AnnotationKind.BOOKMARK.name) {
                            val rects = JSONArray()
                            for (r in PdfRectsCodec.decode(mark.rectsJson)) {
                                rects.put(JSONArray().put(r[0]).put(r[1]).put(r[2]).put(r[3]))
                            }
                            pdf.put("rects", rects)
                        }
                    },
            )
        return BookAnnotation(
            id = id,
            bookId = bookId,
            kind = mark.kind,
            locatorJson = locator.toString(),
            text = mark.text.ifEmpty { null },
            note = mark.note.ifEmpty { null },
            tint = null,
            chapter = null,
            position = mark.page + 1,
            totalProgression = null,
            createdAt = mark.createdAt.coerceAtLeast(0),
            updatedAt = mark.updatedAt.coerceAtLeast(0) * 1000,
        )
    }

    fun decode(mark: BookAnnotation): PdfBackupMark? {
        if (mark.kind != AnnotationKind.HIGHLIGHT.name &&
            mark.kind != AnnotationKind.NOTE.name &&
            mark.kind != AnnotationKind.BOOKMARK.name
        ) {
            return null
        }
        val root = runCatching { JSONObject(mark.locatorJson) }.getOrNull() ?: return null
        if (root.optString("href") != HREF) return null
        val pdf = root.optJSONObject("pdf") ?: return null
        val page = pdf.optInt("page", -1)
        if (page < 0) return null
        val locations = root.optJSONObject("locations")
        val offset = locations?.optDouble("progression", 0.0)?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
        val rectsJson = if (mark.kind == AnnotationKind.BOOKMARK.name) {
            ""
        } else {
            val rects = pdf.optJSONArray("rects") ?: return null
            val decoded = PdfRectsCodec.decode(rects.toString())
            if (decoded.isEmpty()) return null
            PdfRectsCodec.encode(decoded)
        }
        return PdfBackupMark(
            kind = mark.kind,
            page = page,
            rectsJson = rectsJson,
            color = pdf.optInt("color", 0),
            text = mark.text.orEmpty(),
            note = mark.note.orEmpty(),
            offsetFraction = offset,
            createdAt = mark.createdAt.coerceAtLeast(0),
            updatedAt = (mark.updatedAt / 1000L).coerceAtLeast(0),
        )
    }
}
