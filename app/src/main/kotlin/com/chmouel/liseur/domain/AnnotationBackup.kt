package com.chmouel.liseur.domain

import com.chmouel.liseur.data.db.BookAnnotation
import com.chmouel.liseur.data.db.AnnotationKind
import com.chmouel.liseur.reader.annotations.HighlightTint
import org.readium.r2.shared.publication.Locator
import org.json.JSONArray
import org.json.JSONObject

/**
 * Carrying highlights, notes and bookmarks off one device and onto
 * another.
 *
 * calibre-web's sync protocol has no room for them — it exchanges where
 * you are in a book and nothing else — so there is nowhere to put them
 * on the server. What there can be is a file: everything you have marked,
 * written out whole, and read back in somewhere else.
 *
 * The format is JSON rather than the Markdown the notebook already
 * offers, because this one has to come back in exactly as it went out.
 * Markdown is for reading; this is for keeping.
 */

/** The one book a set of marks belongs to, as the backup describes it. */
data class BackedUpBook(
    val bookId: String,
    val title: String?,
    val author: String?,
    val annotations: List<BookAnnotation>,
)

/** A book already in this library, for matching a backup against. */
data class KnownBook(val bookId: String, val title: String, val author: String?)

/** What a backup file turned out to contain. */
sealed interface BackupContents {
    data class Readable(val books: List<BackedUpBook>) : BackupContents

    /** The file is not one of ours, or is damaged. */
    data class Unreadable(val reason: String) : BackupContents
}

private const val FORMAT = 1

/**
 * Writes every mark out.
 *
 * The book's title and author travel with its marks so that the same
 * book can be recognised on a device where its file lives somewhere
 * else, and so that a person opening the file can tell what it holds.
 */
fun encodeAnnotationBackup(books: List<BackedUpBook>): String {
    val root = JSONObject()
    root.put("format", FORMAT)
    root.put("application", "liseur")
    val out = JSONArray()
    for (book in books.sortedBy { it.bookId }) {
        val entry = JSONObject()
        entry.put("book_id", book.bookId)
        book.title?.let { entry.put("title", it) }
        book.author?.let { entry.put("author", it) }
        val marks = JSONArray()
        for (a in book.annotations.sortedBy { it.id }) {
            marks.put(
                JSONObject().apply {
                    put("id", a.id)
                    put("kind", a.kind)
                    put("locator", a.locatorJson)
                    a.text?.let { put("text", it) }
                    a.note?.let { put("note", it) }
                    a.tint?.let { put("tint", it) }
                    a.chapter?.let { put("chapter", it) }
                    a.position?.let { put("position", it) }
                    a.totalProgression?.let { put("progression", it) }
                    put("created_at", a.createdAt)
                    put("updated_at", a.updatedAt)
                    a.noteCreatedAt?.let { put("note_created_at", it) }
                    a.noteUpdatedAt?.let { put("note_updated_at", it) }
                },
            )
        }
        entry.put("annotations", marks)
        out.put(entry)
    }
    root.put("books", out)
    return root.toString(2)
}

/**
 * Reads a backup back.
 *
 * Anything unrecognisable is reported rather than thrown, because the
 * person who picked the file is standing there waiting to be told what
 * happened to it, and "nothing" is not an answer.
 */
fun decodeAnnotationBackup(json: String): BackupContents {
    val root = try {
        JSONObject(json)
    } catch (e: org.json.JSONException) {
        return BackupContents.Unreadable(e.message ?: "not a backup file")
    }
    if (root.opt("format") != FORMAT || root.opt("application") != "liseur") {
        return BackupContents.Unreadable("not a supported Liseur annotation backup")
    }
    val books = root.optJSONArray("books")
        ?: return BackupContents.Unreadable("no books in this file")

    val out = mutableListOf<BackedUpBook>()
    val bookIds = mutableSetOf<String>()
    val annotationIds = mutableSetOf<String>()
    for (i in 0 until books.length()) {
        val entry = books.optJSONObject(i) ?: return BackupContents.Unreadable("invalid book")
        val bookId = (entry.opt("book_id") as? String)?.takeIf { it.isNotEmpty() }
            ?: return BackupContents.Unreadable("missing book identity")
        if (!bookIds.add(bookId)) return BackupContents.Unreadable("duplicate book identity")
        if (listOf("title", "author").any { !entry.isNull(it) && entry.opt(it) !is String }) {
            return BackupContents.Unreadable("invalid book metadata")
        }
        val marks = entry.optJSONArray("annotations")
            ?: return BackupContents.Unreadable("missing annotations")
        val annotations = mutableListOf<BookAnnotation>()
        for (j in 0 until marks.length()) {
            val m = marks.optJSONObject(j) ?: return BackupContents.Unreadable("invalid annotation")
            val id = (m.opt("id") as? String)?.takeIf { it.isNotEmpty() }
                ?: return BackupContents.Unreadable("missing annotation identity")
            if (!annotationIds.add(id)) return BackupContents.Unreadable("duplicate annotation identity")
            if (
                AnnotationKind.entries.none { it.name == m.opt("kind") } ||
                m.opt("locator") !is String ||
                !m.isTimestamp("created_at") ||
                listOf("updated_at", "note_created_at", "note_updated_at").any {
                    !m.isNull(it) && !m.isTimestamp(it)
                } ||
                (!m.isNull("position") && (!m.isInteger("position") || m.optLong("position") !in 1..Int.MAX_VALUE.toLong())) ||
                (!m.isNull("tint") && HighlightTint.entries.none { it.name == m.opt("tint") }) ||
                listOf("text", "note", "tint", "chapter").any {
                    !m.isNull(it) && m.opt(it) !is String
                } ||
                (!m.isNull("progression") &&
                    ((m.opt("progression") as? Number)?.toDouble()?.let { it.isFinite() && it in 0.0..1.0 } != true))
            ) {
                return BackupContents.Unreadable("invalid annotation fields")
            }
            if (m.optLong("updated_at") == 0L && m.getLong("created_at") > Long.MAX_VALUE / 1000) {
                return BackupContents.Unreadable("annotation timestamp overflow")
            }
            if (m.optString("kind") != AnnotationKind.BOOK_NOTE.name &&
                runCatching { Locator.fromJSON(JSONObject(m.getString("locator"))) }.getOrNull() == null
            ) {
                return BackupContents.Unreadable("invalid annotation locator")
            }
            annotations += BookAnnotation(
                id = id,
                bookId = bookId,
                kind = m.optString("kind").ifEmpty { "HIGHLIGHT" },
                locatorJson = m.optString("locator"),
                text = m.optStringOrNull("text"),
                note = m.optStringOrNull("note"),
                tint = m.optStringOrNull("tint"),
                chapter = m.optStringOrNull("chapter"),
                position = if (!m.isNull("position")) m.optInt("position") else null,
                totalProgression = if (!m.isNull("progression")) m.optDouble("progression") else null,
                createdAt = m.optLong("created_at"),
                updatedAt = m.optLong("updated_at"),
                noteCreatedAt = m.optLongOrNull("note_created_at"),
                noteUpdatedAt = m.optLongOrNull("note_updated_at"),
            )
        }
        out += BackedUpBook(
            bookId = bookId,
            title = entry.optStringOrNull("title"),
            author = entry.optStringOrNull("author"),
            annotations = annotations,
        )
    }
    return BackupContents.Readable(out)
}

/** Matches a book's marks or keeps them at the archived URL. */
fun matchBackedUpBook(
    backedUp: BackedUpBook,
    known: List<KnownBook>,
): String = matchBackedUpBookUrl(backedUp.bookId, backedUp.title, backedUp.author, known) ?: backedUp.bookId

private fun JSONObject.isInteger(key: String): Boolean =
    opt(key) is Int || opt(key) is Long

private fun JSONObject.isTimestamp(key: String): Boolean =
    isInteger(key) && (opt(key) as Number).toLong() >= 0

private fun JSONObject.optStringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

private fun JSONObject.optLongOrNull(key: String): Long? =
    if (!has(key) || isNull(key)) null else optLong(key)

/**
 * How much of a backup would land on books that are actually here.
 *
 * The counting is the same `matchBackedUpBook` an import runs, so the
 * preview cannot promise what the import would not deliver. Pure so it
 * can be answered without a phone.
 */
fun previewBackupMatch(
    contents: BackupContents.Readable,
    known: List<KnownBook>,
    aliases: Map<String, String> = emptyMap(),
): BackupMatch {
    var matchedBooks = 0
    var matchedMarks = 0
    for (book in contents.books) {
        val target = aliases[book.bookId] ?: matchBackedUpBook(book, known)
        if (book.bookId in aliases || target != book.bookId || known.any { it.bookId == book.bookId }) {
            matchedBooks += 1
            matchedMarks += book.annotations.size
        }
    }
    return BackupMatch(
        books = contents.books.size,
        marks = contents.books.sumOf { it.annotations.size },
        matchedBooks = matchedBooks,
        matchedMarks = matchedMarks,
    )
}

/** What a backup would do here, counted. */
data class BackupMatch(
    val books: Int,
    val marks: Int,
    /** Books whose marks would land somewhere in this library. */
    val matchedBooks: Int,
    val matchedMarks: Int,
)
