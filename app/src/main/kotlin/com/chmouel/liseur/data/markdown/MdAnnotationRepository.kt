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
 *
 * Two identities live on every row: the local primary key (`note_id` /
 * `bookmark_id`), which picks the row out of this database, and `wire_id`, the
 * protocol identity liseur-sync knows it by. The local key never changes; the
 * wire id is assigned once — at creation when [deviceKey] is available, or
 * later by [ensureWireId] / [assignMissingWireIds] for rows that predate v8 —
 * and is written back to the `wire_id` column alone.
 */
class MdAnnotationRepository(
    private val db: MdDatabase,
    private val deviceKey: suspend () -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis,
    /**
     * Called after a local write has been committed, with the book whose mark
     * changed. The container wires it to a book-level sync request; it is a
     * plain callback so the repository stays free of Android and sync types.
     */
    private val onLocalChanged: (String) -> Unit = {},
    /**
     * The liseur-sync account connected right now, or null when none is (or
     * the connection is not liseur-sync). New marks are written under it; a
     * null owner means locally unowned until the first account pushes it.
     */
    private val currentAccount: suspend () -> String? = { null },
) {

    companion object {
        /** Stable anchor from the selected passage within a chapter. */
        fun anchorFor(selected: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(selected.toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }.take(16)
        }

        /** Whether [id] looks like a key this device minted locally, not an inbound wire id. */
        fun isLocalNoteId(id: String): Boolean = id.startsWith("n_") || id.startsWith("h_")

        fun isLocalBookmarkId(id: String): Boolean = id.startsWith("b_")

        const val HIGHLIGHT = "HIGHLIGHT"
        const val NOTE = "NOTE"
    }

    fun notes(bookId: String, account: String? = null): Flow<List<MdNote>> =
        db.notes().observeVisible(bookId, account)

    /** The notebook's two lists, kept apart the way the EPUB contents screen does. */
    fun notesOfKind(bookId: String, kind: String, account: String? = null): Flow<List<MdNote>> =
        db.notes().observeKindVisible(bookId, kind, account)

    fun bookmarks(bookId: String, account: String? = null): Flow<List<MdBookmark>> =
        db.bookmarks().observeVisible(bookId, account)

    suspend fun forChapter(bookId: String, chapterId: String, account: String? = null): List<MdNote> =
        db.notes().forChapterVisible(bookId, chapterId, account)

    /** Existing mark on this exact passage of one kind (for the reader's editor). */
    suspend fun existing(bookId: String, chapterId: String, anchor: String, kind: String): MdNote? =
        forChapter(bookId, chapterId).firstOrNull { it.anchor == anchor && it.kind == kind }

    /**
     * The row a local edit on this passage writes to, whatever kind it is now.
     *
     * A paragraph note cleared to a highlight and filled in again is one row,
     * so the lookup cannot be filtered by kind. If an inbound copy ever shares
     * the passage, the locally minted row wins — it is the one the reader made
     * here — and the earliest row is the fallback.
     */
    suspend fun existingAt(bookId: String, chapterId: String, anchor: String): MdNote? =
        existingAt(bookId, chapterId, anchor, currentAccountKey())

    private suspend fun existingAt(
        bookId: String,
        chapterId: String,
        anchor: String,
        account: String?,
    ): MdNote? = pickLocal(db.notes().atAnchorVisible(bookId, chapterId, anchor, account))

    private suspend fun currentAccountKey(): String? =
        currentAccount()?.takeIf { it.isNotBlank() }

    private fun pickLocal(rows: List<MdNote>): MdNote? =
        rows.firstOrNull { isLocalNoteId(it.noteId) } ?: rows.firstOrNull()

    /**
     * A local note id not already taken. The same passage marked under two
     * accounts on one device must not overwrite the other account's row, and
     * each account's visibility hides the other's row from [existingAt].
     */
    private suspend fun uniqueNoteId(base: String): String {
        var candidate = base
        var suffix = 2
        while (db.notes().get(candidate) != null) {
            candidate = "$base-${suffix++}"
        }
        return candidate
    }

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
        val at = now()
        val account = currentAccountKey()
        val existing = existingAt(bookId, chapterId, anchor, account)
        if (note.isBlank()) {
            // Clearing the body turns the paragraph note back into a plain
            // highlight of the same colour — the same row, same ids, same
            // creation time — so it remains one annotation everywhere.
            if (existing == null) return
            db.notes().upsert(
                existing.copy(
                    kind = HIGHLIGHT,
                    note = null,
                    selectedText = selected,
                    tint = tint ?: existing.tint,
                    chapter = chapterTitle ?: existing.chapter,
                    updatedAt = at,
                    selector = ref.selector ?: existing.selector,
                    quoteBefore = ref.before ?: existing.quoteBefore,
                    quoteAfter = ref.after ?: existing.quoteAfter,
                    chapterPath = existing.chapterPath ?: chapterPathOf(bookId, chapterId),
                ),
            )
            onLocalChanged(bookId)
            return
        }
        val noteId = existing?.noteId ?: uniqueNoteId("n_" + anchorFor("$bookId:$chapterId:$anchor"))
        db.notes().upsert(
            MdNote(
                noteId = noteId,
                bookId = bookId,
                chapterId = chapterId,
                anchor = anchor,
                kind = NOTE,
                selectedText = selected,
                note = note,
                tint = tint,
                chapter = chapterTitle ?: existing?.chapter,
                createdAt = existing?.createdAt ?: at,
                updatedAt = at,
                // An edit made from the notebook has no page behind it, so it
                // arrives with no words; keeping the stored ones is what stops
                // rewriting a note from making it un-findable after a re-render.
                selector = ref.selector ?: existing?.selector,
                quoteBefore = ref.before ?: existing?.quoteBefore,
                quoteAfter = ref.after ?: existing?.quoteAfter,
                wireId = existing?.wireId ?: derivedNoteWireId(noteId),
                chapterPath = existing?.chapterPath ?: chapterPathOf(bookId, chapterId),
                ownerAccount = if (existing != null) existing.ownerAccount else account,
            ),
        )
        onLocalChanged(bookId)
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
        val at = now()
        val account = currentAccountKey()
        val existing = existingAt(bookId, chapterId, anchor, account)
        val noteId = existing?.noteId ?: uniqueNoteId("h_" + anchorFor("$bookId:$chapterId:$anchor"))
        db.notes().upsert(
            MdNote(
                noteId = noteId,
                bookId = bookId,
                chapterId = chapterId,
                anchor = anchor,
                kind = HIGHLIGHT,
                selectedText = selected,
                note = null,
                tint = tint,
                chapter = chapterTitle ?: existing?.chapter,
                createdAt = existing?.createdAt ?: at,
                updatedAt = at,
                selector = ref.selector ?: existing?.selector,
                quoteBefore = ref.before ?: existing?.quoteBefore,
                quoteAfter = ref.after ?: existing?.quoteAfter,
                wireId = existing?.wireId ?: derivedNoteWireId(noteId),
                chapterPath = existing?.chapterPath ?: chapterPathOf(bookId, chapterId),
                ownerAccount = if (existing != null) existing.ownerAccount else account,
            ),
        )
        onLocalChanged(bookId)
    }

    suspend fun toggleBookmark(
        bookId: String,
        chapterId: String,
        chapterTitle: String?,
        selected: String?,
        anchor: String,
        ref: MdAnchorRef = MdAnchorRef(),
    ) {
        // Two ribbons may mark the same passage: one made here and one synced
        // in from another device. The toggle only ever picks one row — the
        // locally minted one first, otherwise the earliest — and deletes it by
        // its own primary key, so the other device's ribbon is left alone.
        val account = currentAccountKey()
        val here = db.bookmarks().atAnchorVisible(bookId, chapterId, anchor, account)
        val existing = here.firstOrNull { isLocalBookmarkId(it.bookmarkId) } ?: here.firstOrNull()
        if (existing != null) {
            db.bookmarks().deleteById(existing.bookmarkId)
            onLocalChanged(bookId)
        } else {
            val at = now()
            val base = bookmarkIdFor(bookId, chapterId, anchor)
            var bookmarkId = base
            var suffix = 2
            while (db.bookmarks().get(bookmarkId) != null) {
                bookmarkId = "$base-${suffix++}"
            }
            db.bookmarks().upsert(
                MdBookmark(
                    bookId = bookId,
                    chapterId = chapterId,
                    anchor = anchor,
                    createdAt = at,
                    // The passage travels with the ribbon: the anchor is a hash,
                    // and a list of hashes cannot be read or scrolled back to.
                    text = selected,
                    chapter = chapterTitle,
                    selector = ref.selector,
                    quoteBefore = ref.before,
                    quoteAfter = ref.after,
                    wireId = deviceKey()?.takeIf { it.isNotBlank() }
                        ?.let { MdWireId.forBookmark(it, bookId, chapterId, anchor) },
                    chapterPath = chapterPathOf(bookId, chapterId),
                    bookmarkId = bookmarkId,
                    ownerAccount = account,
                ),
            )
            onLocalChanged(bookId)
        }
    }

    suspend fun recolour(note: MdNote, tint: String) {
        // A row migrated from v7 may still lack its protocol identity; the
        // colour change is the first write that needs it.
        val fresh = db.notes().get(note.noteId) ?: note
        ensureWireId(fresh)
        // The same legacy row may also lack the chapter path its wire locator
        // needs. The chapter is still here, so fill the path it names.
        if (fresh.chapterPath == null && fresh.chapterId.isNotBlank()) {
            chapterPathOf(fresh.bookId, fresh.chapterId)?.let { path ->
                db.notes().setChapterPathIfUnset(fresh.noteId, path)
            }
        }
        db.notes().setTint(note.noteId, tint, now())
        onLocalChanged(note.bookId)
    }

    suspend fun deleteNote(id: String) {
        val bookId = db.notes().get(id)?.bookId ?: return
        db.notes().delete(id)
        onLocalChanged(bookId)
    }

    suspend fun deleteBookmark(bookmark: MdBookmark) {
        val bookId = db.bookmarks().get(bookmark.bookmarkId)?.bookId ?: return
        db.bookmarks().deleteById(bookmark.bookmarkId)
        onLocalChanged(bookId)
    }

    /**
     * Returns the wire id of [note], assigning and persisting it if the row
     * predates v8 and has none yet. Only the `wire_id` column is written;
     * `note_id`, `created_at` and every content column stay untouched. Null
     * when no device key is available, in which case the row stays unassigned.
     */
    suspend fun ensureWireId(note: MdNote): String? {
        note.wireId?.let { return it }
        val key = deviceKey()?.takeIf { it.isNotBlank() } ?: return null
        db.notes().setWireIdIfUnset(note.noteId, MdWireId.forNote(key, note.noteId))
        return db.notes().get(note.noteId)?.wireId
    }

    /** Same contract as [ensureWireId] for a bookmark; the local primary key never changes. */
    suspend fun ensureWireId(bookmark: MdBookmark): String? {
        bookmark.wireId?.let { return it }
        val key = deviceKey()?.takeIf { it.isNotBlank() } ?: return null
        db.bookmarks().setWireIdIfUnset(
            bookmark.bookmarkId,
            MdWireId.forBookmark(key, bookmark.bookId, bookmark.chapterId, bookmark.anchor),
        )
        return db.bookmarks().get(bookmark.bookmarkId)?.wireId
    }

    /**
     * Assigns wire ids to every note and bookmark that has none, with the
     * provider's device key unless [key] is given. Returns how many rows were
     * written. Each update is conditional on `wire_id IS NULL`, so a row that
     * was assigned meanwhile keeps its first value.
     */
    suspend fun assignMissingWireIds(key: String? = null): Int {
        val device = (key ?: deviceKey())?.takeIf { it.isNotBlank() } ?: return 0
        var assigned = 0
        for (note in db.notes().missingWireId()) {
            assigned += db.notes().setWireIdIfUnset(note.noteId, MdWireId.forNote(device, note.noteId))
        }
        for (bookmark in db.bookmarks().missingWireId()) {
            assigned += db.bookmarks().setWireIdIfUnset(
                bookmark.bookmarkId,
                MdWireId.forBookmark(device, bookmark.bookId, bookmark.chapterId, bookmark.anchor),
            )
        }
        return assigned
    }

    private suspend fun derivedNoteWireId(noteId: String): String? =
        deviceKey()?.takeIf { it.isNotBlank() }?.let { MdWireId.forNote(it, noteId) }

    /** The chapter's original relative path, kept beside the mark for sync. */
    private suspend fun chapterPathOf(bookId: String, chapterId: String): String? =
        db.chapters().get(chapterId)?.takeIf { it.bookId == bookId }?.ident

}
