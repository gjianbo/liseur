package com.chmouel.liseur.data.markdown

import kotlinx.coroutines.flow.Flow
import java.security.MessageDigest

/**
 * Notes, highlights and bookmarks for Markdown books.
 *
 * Markdown has no Readium locator, so a mark is keyed by
 * `chapter_id + anchor`, where the anchor is derived from the selected text.
 * This is deliberately its own repository in data/markdown: nothing here
 * touches the upstream annotations table or its CFI model.
 */
class MdAnnotationRepository(private val db: MdDatabase) {

    companion object {
        /** Stable anchor from the selected passage within a chapter. */
        fun anchorFor(selected: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(selected.toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }.take(16)
        }
    }

    fun notes(bookId: String): Flow<List<MdNote>> = db.notes().observe(bookId)

    /** The notebook's two lists, kept apart the way the EPUB contents screen does. */
    fun notesOfKind(bookId: String, kind: String): Flow<List<MdNote>> =
        db.notes().observeKind(bookId, kind)

    fun bookmarks(bookId: String): Flow<List<MdBookmark>> = db.bookmarks().observe(bookId)

    suspend fun forChapter(bookId: String, chapterId: String): List<MdNote> =
        db.notes().forChapter(bookId, chapterId)

    /** Existing mark on this exact passage, if any (for editing). */
    suspend fun existing(bookId: String, chapterId: String, anchor: String, kind: String): MdNote? =
        forChapter(bookId, chapterId).firstOrNull { it.anchor == anchor && it.kind == kind }

    suspend fun saveNote(
        bookId: String,
        chapterId: String,
        chapterTitle: String?,
        selected: String,
        note: String,
        tint: String?,
        anchor: String,
        /** The block and the words around the passage; empty when the page could not say. */
        ref: MdAnchorRef = MdAnchorRef(),
    ) {
        val existing = existing(bookId, chapterId, anchor, "NOTE")
        if (note.isBlank()) {
            if (existing != null) {
                db.notes().delete(existing.noteId)
                saveHighlight(bookId, chapterId, chapterTitle, selected, tint ?: existing.tint, anchor, ref)
            }
            return
        }
        db.notes().upsert(
            MdNote(
                noteId = existing?.noteId ?: "n_" + anchorFor("$bookId:$chapterId:$anchor"),
                bookId = bookId,
                chapterId = chapterId,
                anchor = anchor,
                kind = "NOTE",
                selectedText = selected,
                note = note,
                tint = tint,
                chapter = chapterTitle,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
                // An edit made from the notebook has no page behind it, so it
                // arrives with no words; keeping the stored ones is what stops
                // rewriting a note from making it un-findable after a re-render.
                selector = ref.selector ?: existing?.selector,
                quoteBefore = ref.before ?: existing?.quoteBefore,
                quoteAfter = ref.after ?: existing?.quoteAfter,
            ),
        )
    }

    suspend fun saveHighlight(
        bookId: String,
        chapterId: String,
        chapterTitle: String?,
        selected: String,
        tint: String?,
        anchor: String,
        ref: MdAnchorRef = MdAnchorRef(),
    ) {
        val existing = existing(bookId, chapterId, anchor, "HIGHLIGHT")
        db.notes().upsert(
            MdNote(
                noteId = existing?.noteId ?: "h_" + anchorFor("$bookId:$chapterId:$anchor"),
                bookId = bookId,
                chapterId = chapterId,
                anchor = anchor,
                kind = "HIGHLIGHT",
                selectedText = selected,
                note = existing?.note,
                tint = tint,
                chapter = chapterTitle,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
                selector = ref.selector ?: existing?.selector,
                quoteBefore = ref.before ?: existing?.quoteBefore,
                quoteAfter = ref.after ?: existing?.quoteAfter,
            ),
        )
    }

    suspend fun toggleBookmark(
        bookId: String,
        chapterId: String,
        chapterTitle: String?,
        selected: String?,
        anchor: String,
        ref: MdAnchorRef = MdAnchorRef(),
    ) {
        // Bookmark upsert is idempotent on (book, chapter, anchor); a second
        // tap clears it, so the ribbon behaves like a toggle.
        if (db.bookmarks().exists(bookId, chapterId, anchor) > 0) {
            db.bookmarks().delete(bookId, chapterId, anchor)
        } else {
            db.bookmarks().upsert(
                MdBookmark(
                    bookId = bookId,
                    chapterId = chapterId,
                    anchor = anchor,
                    // The passage travels with the ribbon: the anchor is a hash,
                    // and a list of hashes cannot be read or scrolled back to.
                    text = selected,
                    chapter = chapterTitle,
                    selector = ref.selector,
                    quoteBefore = ref.before,
                    quoteAfter = ref.after,
                ),
            )
        }
    }

    suspend fun recolour(note: MdNote, tint: String) =
        db.notes().setTint(note.noteId, tint, System.currentTimeMillis())

    suspend fun deleteNote(id: String) = db.notes().delete(id)

    suspend fun deleteBookmark(bookmark: MdBookmark) =
        db.bookmarks().delete(bookmark.bookId, bookmark.chapterId, bookmark.anchor)
}
