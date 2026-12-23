package com.chmouel.liseur.domain

import org.json.JSONArray
import org.json.JSONObject

/**
 * A Markdown book's exact place, as the backup file writes it.
 *
 * The EPUB path has no such entry: a Readium locator already carries the whole
 * place. A Markdown book's place is a chapter plus a DOM anchor, and the anchor
 * is a character offset — the same four "words around it" columns the reader
 * merges with, so a restored place still resolves after a re-render.
 *
 * Kept apart from `positions.json` (which carries `reading_progress`, the
 * shelf's progression) because the two are written and merged on different
 * rules: a progression is a percentage any device can recompute, an anchor is
 * only meaningful against the chapter it was taken from.
 */
data class BackedUpMdPosition(
    val bookId: String,
    val chapterId: String,
    val anchor: String?,
    val selector: String? = null,
    val quoteBefore: String? = null,
    val quoteHighlight: String? = null,
    val quoteAfter: String? = null,
    /** Milliseconds, as `md_progress` stores it. */
    val updatedAt: Long,
    val chapterFraction: Double? = null,
)

fun decodeMdPositionBackup(text: String): List<BackedUpMdPosition> {
    val root = JSONObject(text)
    require(root.opt("format") == 1 && root.opt("application") == "liseur")
    val entries = root.getJSONArray("positions")
    val ids = mutableSetOf<String>()
    return List(entries.length()) { index ->
        val entry = entries.getJSONObject(index)
        val bookId = entry.opt("book_id") as? String
        require(!bookId.isNullOrBlank() && ids.add(bookId))
        val chapterId = entry.opt("chapter_id") as? String
        require(!chapterId.isNullOrBlank())
        val updatedAt = entry.opt("updated_at")
        require((updatedAt is Long || updatedAt is Int) && (updatedAt as Number).toLong() >= 0)
        fun text(key: String): String? = if (entry.isNull(key)) null else {
            entry.opt(key) as? String ?: error("Invalid $key")
        }
        BackedUpMdPosition(
            bookId = bookId,
            chapterId = chapterId,
            anchor = text("anchor"),
            selector = text("selector"),
            quoteBefore = text("quote_before"),
            quoteHighlight = text("quote_highlight"),
            quoteAfter = text("quote_after"),
            updatedAt = (updatedAt as Number).toLong(),
            chapterFraction = (entry.opt("chapter_fraction") as? Number)?.toDouble()?.takeIf { it in 0.0..1.0 },
        )
    }
}

fun encodeMdPositionBackup(positions: List<BackedUpMdPosition>): ByteArray {
    val root = JSONObject()
        .put("format", 1)
        .put("application", "liseur")
        .put(
            "positions",
            JSONArray().also { array ->
                for (position in positions) {
                    array.put(
                        JSONObject()
                            .put("book_id", position.bookId)
                            .put("chapter_id", position.chapterId)
                            .put("anchor", position.anchor ?: JSONObject.NULL)
                            .put("selector", position.selector ?: JSONObject.NULL)
                            .put("quote_before", position.quoteBefore ?: JSONObject.NULL)
                            .put("quote_highlight", position.quoteHighlight ?: JSONObject.NULL)
                            .put("quote_after", position.quoteAfter ?: JSONObject.NULL)
                            .put("updated_at", position.updatedAt)
                            .put("chapter_fraction", position.chapterFraction),
                    )
                }
            },
        )
    return root.toString().toByteArray(Charsets.UTF_8)
}
