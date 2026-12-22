package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.markdown.MdAnnotationRepository
import com.chmouel.liseur.data.markdown.MdAnnotationSync as SyncRow
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdWireId

/**
 * Why a Markdown mark is not on the server yet, or why a synced-in mark no
 * longer fits the page it names.
 *
 * The four reasons are the vocabulary the notebook shows when the reader taps
 * a mark's badge. They are derived only from what is already stored — the
 * local row, the sync row for the signed-in account and the same
 * [MdAnnotationWire.offer] the push phase uses — so opening the notebook never
 * writes anything and never asks the network.
 */
enum class MdSyncReason {
    /** The paragraph note's body is over the server's 16 KiB limit; kept whole here. */
    BODY_TOO_LONG,

    /** The server deferred this mark (per-work cap reached, or a clock too far ahead). */
    SERVER_FULL,

    /** In flight, waiting to be pushed, or refused until the reader edits it. */
    WAIT_RETRY,

    /** The mark carries no anchor the page can use (legacy text hash, missing path or locator). */
    RELOCATE,
}

/** What the notebook shows beside one row, if anything. */
sealed interface MdMarkNotice {
    /** Local mark that is not on the server yet. */
    data class Unsynced(val reason: MdSyncReason) : MdMarkNotice

    /** Synced-in mark whose chapter or passage this device cannot place. */
    data object NeedsReconfirm : MdMarkNotice
}

/** Notices for the three notebook tabs of one book, keyed by local row id. */
data class MdBookNotices(
    val notes: Map<String, MdMarkNotice> = emptyMap(),
    val bookmarks: Map<String, MdMarkNotice> = emptyMap(),
)

/**
 * Read-only mapping from local marks to their notebook notice.
 *
 * A Markdown mark is identified by its local primary key on the page and by its
 * wire id on the sync tables. The notebook lists local rows, so this maps each
 * one through the sync row keyed by `wire_id` for the current liseur-sync
 * account. With no liseur-sync account there is no annotation sync at all and
 * every mark is reported as in sync (no badge).
 */
object MdAnnotationNotices {

    /** The annotation sync account key, or null when the connection cannot sync annotations. */
    fun accountKeyFor(isLiseurSync: Boolean, accountKey: String?): String? =
        accountKey?.takeIf { isLiseurSync && it.isNotBlank() }

    /**
     * Whether [note] was created locally on this device: either its local key
     * still has the `n_`/`h_` shape, or it was restored from a backup or a
     * 409 delete conflict and its wire id is exactly the one [MdWireId]
     * derives from this device's key and the note's local key (both `h_` and
     * `n_` candidates, since a paragraph note and a highlight share a passage).
     */
    fun isLocalOriginNote(note: MdNote, deviceKey: String? = null): Boolean {
        if (MdAnnotationRepository.isLocalNoteId(note.noteId)) return true
        val wire = note.wireId ?: return false
        val key = deviceKey?.takeIf { it.isNotBlank() } ?: return false
        val anchor = MdAnnotationRepository.anchorFor("${note.bookId}:${note.chapterId}:${note.anchor}")
        return wire == MdWireId.forNote(key, "h_$anchor") || wire == MdWireId.forNote(key, "n_$anchor")
    }

    /** Whether [note] came from another device or a server write rather than this device's editor. */
    fun isInboundNote(note: MdNote, deviceKey: String? = null): Boolean =
        !isLocalOriginNote(note, deviceKey)

    /**
     * Whether [bookmark] was created locally on this device: by its `b_` local
     * key, or by the wire id [MdWireId.forBookmark] derives from this device's
     * key and the ribbon's place (a backup or 409-restored local ribbon).
     */
    fun isLocalOriginBookmark(bookmark: MdBookmark, deviceKey: String? = null): Boolean {
        if (MdAnnotationRepository.isLocalBookmarkId(bookmark.bookmarkId)) return true
        val wire = bookmark.wireId ?: return false
        val key = deviceKey?.takeIf { it.isNotBlank() } ?: return false
        return wire == MdWireId.forBookmark(key, bookmark.bookId, bookmark.chapterId, bookmark.anchor)
    }

    /** Whether [bookmark] came from another device or a server write. */
    fun isInboundBookmark(bookmark: MdBookmark, deviceKey: String? = null): Boolean =
        !isLocalOriginBookmark(bookmark, deviceKey)

    /** No chapter row this device can open for [chapterId]. */
    fun chapterMissing(chapterId: String, chapters: List<MdChapter>): Boolean =
        chapterId.isBlank() || chapters.none { it.chapterId == chapterId }

    /**
     * Notice for one note, or null when there is nothing to say.
     *
     * [rows] is the account's `md_annotation_sync` rows for this book, keyed by
     * wire id. A mark with no sync row yet (never offered) is not badged: its
     * first push will either confirm it or record a reason. A synced-in row
     * whose chapter is missing is [MdMarkNotice.NeedsReconfirm] once it is not
     * itself waiting on a local change.
     */
    fun noteNotice(
        note: MdNote,
        rows: Map<String, SyncRow>,
        chapters: List<MdChapter>,
        now: Long,
        deviceKey: String? = null,
    ): MdMarkNotice? {
        val row = note.wireId?.let { rows[it] }
        val index = chapters.indexOfFirst { it.chapterId == note.chapterId }.let { if (it < 0) 0 else it }
        val offer = MdAnnotationWire.offer(
            note,
            workId = row?.workId.orEmpty(),
            editionSha = null,
            baseRev = row?.rev ?: 0,
            chapterIndex = index,
            chapterCount = chapters.size,
            deviceKey = null,
        )
        blockedNotice(offer)?.let { return it }
        val item = (offer as? MdAnnotationWire.Offer.Sendable)?.item
        if (item != null) {
            rowNotice(row, item.fingerprint, now)?.let { return it }
        }
        if (isInboundNote(note, deviceKey) && chapterMissing(note.chapterId, chapters)) {
            return MdMarkNotice.NeedsReconfirm
        }
        return null
    }

    /** Same contract as [noteNotice] for a bookmark. */
    fun bookmarkNotice(
        bookmark: MdBookmark,
        rows: Map<String, SyncRow>,
        chapters: List<MdChapter>,
        now: Long,
        deviceKey: String? = null,
    ): MdMarkNotice? {
        val row = bookmark.wireId?.let { rows[it] }
        val index = chapters.indexOfFirst { it.chapterId == bookmark.chapterId }.let { if (it < 0) 0 else it }
        val offer = MdAnnotationWire.offer(
            bookmark,
            workId = row?.workId.orEmpty(),
            editionSha = null,
            baseRev = row?.rev ?: 0,
            chapterIndex = index,
            chapterCount = chapters.size,
            deviceKey = null,
        )
        blockedNotice(offer)?.let { return it }
        val item = (offer as? MdAnnotationWire.Offer.Sendable)?.item
        if (item != null) {
            rowNotice(row, item.fingerprint, now)?.let { return it }
        }
        if (isInboundBookmark(bookmark, deviceKey) && chapterMissing(bookmark.chapterId, chapters)) {
            return MdMarkNotice.NeedsReconfirm
        }
        return null
    }

    /**
     * Notices for every mark of one book under [accountKey].
     *
     * Returns empty maps with no account (or a non liseur-sync one): marks keep
     * their local rows and simply carry no sync badge.
     */
    fun forBook(
        rows: List<SyncRow>,
        accountKey: String?,
        chapters: List<MdChapter>,
        notes: List<MdNote>,
        bookmarks: List<MdBookmark>,
        now: Long,
        deviceKey: String? = null,
    ): MdBookNotices {
        if (accountKey == null) return MdBookNotices()
        val byWire = rows.filter { it.accountKey == accountKey }.associateBy { it.wireId }
        val noteNotices = buildMap {
            notes.filter { it.ownerAccount == null || it.ownerAccount == accountKey }.forEach { note ->
                noteNotice(note, byWire, chapters, now, deviceKey)?.let { put(note.noteId, it) }
            }
        }
        val bookmarkNotices = buildMap {
            bookmarks.filter { it.ownerAccount == null || it.ownerAccount == accountKey }.forEach { mark ->
                bookmarkNotice(mark, byWire, chapters, now, deviceKey)?.let { put(mark.bookmarkId, it) }
            }
        }
        return MdBookNotices(noteNotices, bookmarkNotices)
    }

    /**
     * A local reason from [MdAnnotationWire.offer], mapped onto the notebook's
     * four words.
     *
     * `MISSING_WIRE_ID` is deliberately silent: a legacy row that has not been
     * offered yet is waiting for its first sync, not failing. Anchor and path
     * problems mean the page no longer knows where the mark belongs; the other
     * local blocks are treated as waiting for the next attempt.
     */
    private fun blockedNotice(offer: MdAnnotationWire.Offer): MdMarkNotice? {
        val blocked = offer as? MdAnnotationWire.Offer.Blocked ?: return null
        return when (blocked.reason) {
            MdAnnotationWire.LocalReason.BODY_TOO_LONG ->
                MdMarkNotice.Unsynced(MdSyncReason.BODY_TOO_LONG)

            MdAnnotationWire.LocalReason.LEGACY_ANCHOR,
            MdAnnotationWire.LocalReason.MISSING_CHAPTER_PATH,
            MdAnnotationWire.LocalReason.LOCATOR_TOO_LONG,
            ->
                MdMarkNotice.Unsynced(MdSyncReason.RELOCATE)

            MdAnnotationWire.LocalReason.MISSING_WIRE_ID -> null

            else -> MdMarkNotice.Unsynced(MdSyncReason.WAIT_RETRY)
        }
    }

    /**
     * A sync row's own verdict on the current content [fingerprint].
     *
     * An acknowledged row with nothing pending and nothing refused is in sync.
     * A pending write or delete, or a permanent refusal of this exact content,
     * is waiting for a retry; a deferred retry is the server asking for time.
     */
    private fun rowNotice(row: SyncRow?, fingerprint: String, now: Long): MdMarkNotice? {
        if (row == null) return null
        if (row.pendingKind != null) return MdMarkNotice.Unsynced(MdSyncReason.WAIT_RETRY)
        if (row.rejectedFingerprint != null && row.rejectedFingerprint == fingerprint) {
            return MdMarkNotice.Unsynced(MdSyncReason.WAIT_RETRY)
        }
        if (row.ackedFingerprint == fingerprint) return null
        if (row.retryNotBefore > now) return MdMarkNotice.Unsynced(MdSyncReason.SERVER_FULL)
        return MdMarkNotice.Unsynced(MdSyncReason.WAIT_RETRY)
    }
}
