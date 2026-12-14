package com.chmouel.liseur.domain

import com.chmouel.liseur.data.db.BookAnnotation
import com.chmouel.liseur.data.markdown.MdAnchorRef
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdAnnotationRepository
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.anchorRef
import com.chmouel.liseur.reader.progress.ExactLocatorAnchor
import com.chmouel.liseur.reader.progress.ViewportTextAnchor
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType

/**
 * A Markdown mark, written the way the backup file writes an EPUB one.
 *
 * The annotation backup has one format for both readers (`AnnotationBackup`),
 * which is what makes "export everything, restore it on the new phone" mean
 * everything. A Markdown mark therefore has to look like a `BookAnnotation` for
 * as long as the file is being written or read — and stop looking like one the
 * moment it is stored again, because it belongs in `md_note`.
 *
 * The locator is where the two differ, so it is where the round trip is won or
 * lost. Readium's `otherLocations` carries three Markdown-only keys beside the
 * anchor the EPUB reader already understands:
 *
 * | Key | Why |
 * |---|---|
 * | `liseurAnchor` + `cssSelector` | written by `ExactLocatorAnchor.mark`, so the words come back as a `ViewportTextAnchor` |
 * | `mdAnchor` | the offset (`r:12:20`, `b:3:0.4`), the fast path the reader tries first |
 * | `mdChapter` | which chapter of `md_chapter` the mark belongs to |
 *
 * Without `mdChapter` a restored mark has nowhere to go, so an annotation whose
 * locator lacks it is skipped rather than guessed at.
 */
private const val MD_ANCHOR = "mdAnchor"
private const val MD_CHAPTER = "mdChapter"

/** A note or a highlight, as a backup entry. */
fun MdNote.toBackupAnnotation(): BookAnnotation = BookAnnotation(
    id = noteId,
    bookId = MdShelfBridge.urlFor(bookId),
    kind = kind,
    locatorJson = locatorJson(bookId, chapterId, anchor, anchorRef()),
    text = selectedText,
    note = note,
    tint = tint,
    chapter = chapter,
    position = null,
    totalProgression = null,
    createdAt = createdAt,
    // The backup speaks microseconds (it is what liseur-sync compares at);
    // md_note stores milliseconds, like the rest of this database.
    updatedAt = updatedAt * 1000,
)

/** A ribbon, as a backup entry. */
fun MdBookmark.toBackupAnnotation(): BookAnnotation = BookAnnotation(
    // A ribbon has no id of its own — its key is (book, chapter, anchor) — and
    // the backup file needs one. Derived from the same three things, so the same
    // ribbon exports to the same id on every device and a second import is a
    // duplicate rather than a copy.
    id = "b_" + MdAnnotationRepository.anchorFor("$bookId:$chapterId:$anchor"),
    bookId = MdShelfBridge.urlFor(bookId),
    kind = BOOKMARK,
    locatorJson = locatorJson(bookId, chapterId, anchor, anchorRef()),
    text = text,
    note = null,
    tint = null,
    chapter = chapter,
    position = null,
    totalProgression = null,
    createdAt = createdAt,
    updatedAt = createdAt * 1000,
)

/** The note [this] describes, or null when it cannot be placed in a chapter. */
fun BookAnnotation.toMdNote(): MdNote? {
    val placed = placement() ?: return null
    return MdNote(
        noteId = id,
        bookId = placed.bookId,
        chapterId = placed.chapterId,
        anchor = placed.anchor,
        kind = kind,
        selectedText = text,
        note = note,
        tint = tint,
        chapter = chapter,
        createdAt = createdAt,
        updatedAt = updatedAt / 1000,
        selector = placed.ref?.cssSelector,
        quoteBefore = placed.ref?.before,
        quoteAfter = placed.ref?.after,
    )
}

/** The ribbon [this] describes, or null when it cannot be placed in a chapter. */
fun BookAnnotation.toMdBookmark(): MdBookmark? {
    val placed = placement() ?: return null
    return MdBookmark(
        bookId = placed.bookId,
        chapterId = placed.chapterId,
        anchor = placed.anchor,
        createdAt = createdAt,
        text = text,
        chapter = chapter,
        selector = placed.ref?.cssSelector,
        quoteBefore = placed.ref?.before,
        quoteAfter = placed.ref?.after,
    )
}

private const val BOOKMARK = "BOOKMARK"

private data class Placement(
    val bookId: String,
    val chapterId: String,
    val anchor: String,
    val ref: ViewportTextAnchor?,
)

/**
 * Where a backed-up Markdown mark belongs, read out of its locator.
 *
 * Null for anything that cannot be placed: a mark whose locator has no
 * `mdChapter` came from something else, and dropping it is better than filing
 * it under a chapter that does not exist.
 */
private fun BookAnnotation.placement(): Placement? {
    val locator = runCatching { Locator.fromJSON(JSONObject(locatorJson)) }.getOrNull() ?: return null
    val chapterId = locator.locations.otherLocations[MD_CHAPTER] as? String ?: return null
    val anchor = locator.locations.otherLocations[MD_ANCHOR] as? String ?: return null
    val bookId = bookId.removePrefix(MdShelfBridge.URL_PREFIX).takeIf { it != bookId } ?: return null
    return Placement(bookId, chapterId, anchor, ExactLocatorAnchor.anchorIn(locator))
}

/**
 * The locator a Markdown mark travels as.
 *
 * Built with `MdAnchors.locator` when the mark knows its words, so the anchor
 * the EPUB reader understands is written by the same code that reads it. A mark
 * made before the anchors existed gets the chapter and the offset and nothing
 * else, which is all it knows.
 */
private fun locatorJson(bookId: String, chapterId: String, anchor: String, ref: MdAnchorRef): String {
    val base = MdAnchors.locator(bookId, chapterId, ref)
        ?: Locator(
            href = requireNotNull(Url(MdAnchors.href(bookId, chapterId))),
            mediaType = MediaType.XHTML,
        )
    val carried = base.locations.otherLocations + mapOf(
        MD_ANCHOR to anchor,
        MD_CHAPTER to chapterId,
    )
    return base.copy(locations = base.locations.copy(otherLocations = carried)).toJSON().toString()
}
