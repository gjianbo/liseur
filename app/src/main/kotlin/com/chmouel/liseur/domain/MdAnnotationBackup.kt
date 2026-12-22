package com.chmouel.liseur.domain

import com.chmouel.liseur.data.db.AnnotationKind
import com.chmouel.liseur.data.db.BookAnnotation
import com.chmouel.liseur.data.markdown.MdAnchorRef
import com.chmouel.liseur.data.markdown.MdAnnotationRepository
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdWireId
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

/** A locator that says nothing, for a mark whose ids Readium will not take. */
private const val NO_LOCATOR = "{}"
private const val MD_CHAPTER = "mdChapter"

/** A note or a highlight, as a backup entry. */
fun MdNote.toBackupAnnotation(): BookAnnotation = BookAnnotation(
    // The backup carries the protocol identity, so a phone that restores it
    // writes back the same annotation other devices already know instead of
    // minting a second one. A mark that has never been assigned one yet (a
    // row from before v8, before its first sync) falls back to its local key;
    // the restore path recognises that shape and assigns a wire id there.
    id = wireId ?: noteId,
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
    // Same rule as notes: the wire id is the backup id once it exists, and the
    // legacy local key is only a marker the restore path upgrades.
    id = wireId ?: bookmarkId,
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
    if (kind != AnnotationKind.NOTE.name && kind != AnnotationKind.HIGHLIGHT.name) return null
    val placed = placement() ?: return null
    // A backup entry written since v8 carries the wire id as its id: restoring
    // it recreates the same row identity and protocol identity, whatever shape
    // the server-side id has (a legacy id with dots or slashes included). Only
    // an old backup's `n_`/`h_` local key is not a wire id: it keeps its row id
    // and leaves `wire_id` NULL for the restore path to assign.
    val wire = id.takeIf { !MdAnnotationRepository.isLocalNoteId(it) && MdWireId.usable(it) }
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
        // A backup written before the field existed carries 0. Falling back to
        // the creation time is what the EPUB side of a restore does too.
        updatedAt = updatedAt.takeIf { it > 0 }?.div(1000) ?: createdAt,
        selector = placed.ref?.cssSelector,
        quoteBefore = placed.ref?.before,
        quoteAfter = placed.ref?.after,
        wireId = wire,
    )
}

/** The ribbon [this] describes, or null when it cannot be placed in a chapter. */
fun BookAnnotation.toMdBookmark(): MdBookmark? {
    if (kind != AnnotationKind.BOOKMARK.name) return null
    val placed = placement() ?: return null
    // Same rule as notes: every id except an old `b_` local key is the wire
    // identity, kept verbatim on restore (only usable ids; legacy remote ids
    // with dots or slashes stay as they are).
    val wire = id.takeIf { !MdAnnotationRepository.isLocalBookmarkId(it) && MdWireId.usable(it) }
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
        wireId = wire,
        bookmarkId = id,
    )
}

internal fun BookAnnotation.mdBackupChapterId(): String? = placement()?.chapterId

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
    // An id Readium's Url refuses cannot be written as a locator at all.
    // Returning nothing lets the mark be dropped on restore, which is the honest
    // outcome; throwing here would take the whole export down with it.
    val href = Url(MdAnchors.href(bookId, chapterId)) ?: return NO_LOCATOR
    val base = MdAnchors.locator(bookId, chapterId, ref)
        ?: Locator(href = href, mediaType = MediaType.XHTML)
    val carried = base.locations.otherLocations + mapOf(
        MD_ANCHOR to anchor,
        MD_CHAPTER to chapterId,
    )
    return base.copy(locations = base.locations.copy(otherLocations = carried)).toJSON().toString()
}
