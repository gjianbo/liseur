package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.markdown.MdAnnotationRepository
import com.chmouel.liseur.data.markdown.MdAnnotationSync as SyncRow
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdWireId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The notebook's read-only badges: which local marks are unsynced and why,
 * which synced-in marks this device cannot place, and when there is nothing
 * to show. Pure JVM — the rows are the same shapes the sync pass writes.
 */
class MdAnnotationNoticesTest {

    private val account = "acct-1"
    private val work = "work-a"
    private val wire = "md1-0123456789abcdef0123456789abcdef"
    private val now = 1_700_000_000_000L

    private val chapters = listOf(
        MdChapter(
            chapterId = "c1", bookId = "b1", orderSort = 0, ident = "chapters/01.md",
            title = "One", markdown = "# One", html = "<h1>One</h1>", anchor = "c1",
        ),
        MdChapter(
            chapterId = "c2", bookId = "b1", orderSort = 1, ident = "chapters/02.md",
            title = "Two", level = 1, markdown = "# Two", html = "<h1>Two</h1>", anchor = "c2",
        ),
    )

    private fun localNote(
        noteId: String = "h_local1",
        anchor: String = "r:1:2",
        kind: String = MdAnnotationRepository.HIGHLIGHT,
        body: String? = null,
        text: String? = "the passage",
        chapterId: String = "c1",
        chapterPath: String? = "chapters/01.md",
        wireId: String? = wire,
    ) = MdNote(
        noteId = noteId,
        bookId = "b1",
        chapterId = chapterId,
        anchor = anchor,
        kind = kind,
        selectedText = text,
        note = body,
        tint = "YELLOW",
        chapter = "One",
        createdAt = now - 10,
        updatedAt = now - 10,
        wireId = wireId,
        chapterPath = chapterPath,
    )

    private fun row(
        wireId: String = wire,
        accountKey: String = account,
        pendingKind: String? = null,
        rejected: String? = null,
        retryNotBefore: Long = 0,
        rev: Long = 0,
        acked: String? = null,
    ) = SyncRow(
        accountKey = accountKey,
        wireId = wireId,
        bookId = "b1",
        workId = work,
        rev = rev,
        seq = 0,
        ackedFingerprint = acked,
        pendingKind = pendingKind,
        pendingJson = null,
        pendingRev = 0,
        pendingFingerprint = null,
        rejectedFingerprint = rejected,
        retryNotBefore = retryNotBefore,
        updatedAt = now,
    )

    private fun rows(vararg row: SyncRow): Map<String, SyncRow> = row.associateBy { it.wireId }

    private fun fingerprintOf(note: MdNote, index: Int = 0): String =
        MdAnnotationWire.item(note, work, null, 0, index, chapters.size)!!.fingerprint

    @Test
    fun `a pending write shows waiting to retry`() {
        val note = localNote()
        val notice = MdAnnotationNotices.noteNotice(
            note,
            rows(row(pendingKind = SyncRow.PENDING_WRITE)),
            chapters,
            now,
        )
        assertEquals(MdMarkNotice.Unsynced(MdSyncReason.WAIT_RETRY), notice)
    }

    @Test
    fun `a note body over sixteen kibibytes shows body too long`() {
        val note = localNote(kind = MdAnnotationRepository.NOTE, body = "x".repeat(16_385))
        val notice = MdAnnotationNotices.noteNotice(note, emptyMap(), chapters, now)
        assertEquals(MdMarkNotice.Unsynced(MdSyncReason.BODY_TOO_LONG), notice)
    }

    @Test
    fun `a server deferral shows server full until its retry time`() {
        val note = localNote()
        val deferred = row(retryNotBefore = now + 24L * 60 * 60 * 1000)
        assertEquals(
            MdMarkNotice.Unsynced(MdSyncReason.SERVER_FULL),
            MdAnnotationNotices.noteNotice(note, rows(deferred), chapters, now),
        )
        val due = deferred.copy(retryNotBefore = now - 1)
        assertEquals(
            MdMarkNotice.Unsynced(MdSyncReason.WAIT_RETRY),
            MdAnnotationNotices.noteNotice(note, rows(due), chapters, now),
        )
    }

    @Test
    fun `an acknowledged mark with nothing pending or rejected shows no badge`() {
        val note = localNote()
        val acked = row(rev = 1, acked = fingerprintOf(note))
        assertNull(MdAnnotationNotices.noteNotice(note, rows(acked), chapters, now))
    }

    @Test
    fun `a fresh local mark with no sync row is not badged until its first attempt`() {
        assertNull(MdAnnotationNotices.noteNotice(localNote(), emptyMap(), chapters, now))
        val ribbon = MdBookmark(
            bookId = "b1", chapterId = "c1", anchor = "b:3:0.4", createdAt = now - 10,
            text = "a ribbon", chapter = "One", wireId = wire, chapterPath = "chapters/01.md",
            bookmarkId = "b_local1",
        )
        assertNull(MdAnnotationNotices.bookmarkNotice(ribbon, emptyMap(), chapters, now))
    }

    @Test
    fun `a refused payload stays marked unsynced until it is edited`() {
        val note = localNote()
        val refused = row(rejected = fingerprintOf(note))
        assertEquals(
            MdMarkNotice.Unsynced(MdSyncReason.WAIT_RETRY),
            MdAnnotationNotices.noteNotice(note, rows(refused), chapters, now),
        )
        // An edit changes the content fingerprint, so the old refusal no longer
        // matches; the row is simply dirty and still waiting for its next try.
        val edited = note.copy(tint = "PINK", updatedAt = now)
        assertEquals(
            MdMarkNotice.Unsynced(MdSyncReason.WAIT_RETRY),
            MdAnnotationNotices.noteNotice(edited, rows(refused), chapters, now),
        )
    }

    @Test
    fun `a legacy text hash anchor needs repositioning`() {
        val legacy = localNote(anchor = "0123456789abcdef")
        assertEquals(
            MdMarkNotice.Unsynced(MdSyncReason.RELOCATE),
            MdAnnotationNotices.noteNotice(legacy, emptyMap(), chapters, now),
        )
    }

    @Test
    fun `a synced-in mark in a chapter this device lacks needs reconfirming`() {
        val inbound = MdNote(
            noteId = wire,
            bookId = "b1",
            chapterId = "",
            anchor = "r:1:2",
            kind = MdAnnotationRepository.HIGHLIGHT,
            selectedText = "the passage",
            tint = "YELLOW",
            chapter = null,
            createdAt = now - 10,
            updatedAt = now - 10,
            wireId = wire,
            chapterPath = "missing/09.md",
        )
        val acked = row(rev = 1, acked = fingerprintOf(inbound))
        assertEquals(
            MdMarkNotice.NeedsReconfirm,
            MdAnnotationNotices.noteNotice(inbound, rows(acked), chapters, now),
        )
    }

    @Test
    fun `a synced-in ribbon in a missing chapter needs reconfirming too`() {
        val ribbon = MdBookmark(
            bookId = "b1", chapterId = "", anchor = "b:3:0.4", createdAt = now - 10,
            text = "a ribbon", chapter = null, wireId = wire, chapterPath = "missing/09.md",
            bookmarkId = wire,
        )
        val fp = MdAnnotationWire.item(ribbon, work, null, 0, 0, chapters.size)!!.fingerprint
        assertEquals(
            MdMarkNotice.NeedsReconfirm,
            MdAnnotationNotices.bookmarkNotice(ribbon, rows(row(rev = 1, acked = fp)), chapters, now),
        )
    }

    @Test
    fun `with no liseur sync account every mark is unbadged`() {
        assertNull(MdAnnotationNotices.accountKeyFor(false, account))
        assertNull(MdAnnotationNotices.accountKeyFor(true, " "))
        assertNull(MdAnnotationNotices.accountKeyFor(true, null))
        assertEquals(account, MdAnnotationNotices.accountKeyFor(true, account))

        val pending = row(pendingKind = SyncRow.PENDING_WRITE)
        val notices = MdAnnotationNotices.forBook(
            listOf(pending), null, chapters, listOf(localNote()), emptyList(), now,
        )
        assertTrue(notices.notes.isEmpty())
        assertTrue(notices.bookmarks.isEmpty())
    }

    @Test
    fun `notices are keyed by local row ids and only for the signed in account`() {
        val note = localNote()
        val pending = row(pendingKind = SyncRow.PENDING_WRITE)
        val mine = MdAnnotationNotices.forBook(
            listOf(pending), account, chapters, listOf(note), emptyList(), now,
        )
        assertEquals(mapOf("h_local1" to MdMarkNotice.Unsynced(MdSyncReason.WAIT_RETRY)), mine.notes)

        val otherAccount = row(accountKey = "acct-2", pendingKind = SyncRow.PENDING_WRITE)
        val theirs = MdAnnotationNotices.forBook(
            listOf(otherAccount), account, chapters, listOf(note), emptyList(), now,
        )
        assertTrue(theirs.notes.isEmpty())
    }

    @Test
    fun `a wire id derived from this device is local origin not inbound`() {
        val passageHash = MdAnnotationRepository.anchorFor("b1:c1:r:1:2")
        val highlightWire = MdWireId.forNote("device-a", "h_$passageHash")
        val noteWire = MdWireId.forNote("device-a", "n_$passageHash")
        // Restored-from-backup or 409-restored rows get the wire id as their
        // local key; when this device minted that id the row is still local.
        val restoredHighlight = localNote(noteId = highlightWire, wireId = highlightWire)
        val restoredNote = localNote(
            noteId = noteWire, wireId = noteWire, kind = MdAnnotationRepository.NOTE, body = "a thought",
        )
        assertTrue(!MdAnnotationNotices.isInboundNote(restoredHighlight, "device-a"))
        assertTrue(!MdAnnotationNotices.isInboundNote(restoredNote, "device-a"))
        // Without the key, or with another device's key, the id cannot be
        // proven local: it is treated as inbound.
        assertTrue(MdAnnotationNotices.isInboundNote(restoredHighlight, null))
        assertTrue(MdAnnotationNotices.isInboundNote(restoredHighlight, "device-b"))
        assertTrue(MdAnnotationNotices.isInboundNote(restoredNote, "device-b"))

        val ribbonWire = MdWireId.forBookmark("device-a", "b1", "c1", "b:3:0.4")
        val restoredRibbon = MdBookmark(
            bookId = "b1", chapterId = "c1", anchor = "b:3:0.4", createdAt = now - 10,
            text = "a ribbon", chapter = "One", wireId = ribbonWire, chapterPath = "chapters/01.md",
            bookmarkId = ribbonWire,
        )
        assertTrue(!MdAnnotationNotices.isInboundBookmark(restoredRibbon, "device-a"))
        assertTrue(MdAnnotationNotices.isInboundBookmark(restoredRibbon, null))
        assertTrue(MdAnnotationNotices.isInboundBookmark(restoredRibbon, "device-b"))

        // A remote legacy id or another device's md1- id is inbound even with this device's key.
        val remoteLegacy = localNote(noteId = "legacy.id/one", wireId = "legacy.id/one")
        val remoteMd1 = localNote(
            noteId = MdWireId.forNote("device-b", "h_$passageHash"),
            wireId = MdWireId.forNote("device-b", "h_$passageHash"),
        )
        assertTrue(MdAnnotationNotices.isInboundNote(remoteLegacy, "device-a"))
        assertTrue(MdAnnotationNotices.isInboundNote(remoteMd1, "device-a"))
    }

    @Test
    fun `notices only cover marks owned by the signed in account or unowned`() {
        val pending = row(pendingKind = SyncRow.PENDING_WRITE)
        val pendingB = row(accountKey = "acct-B", pendingKind = SyncRow.PENDING_WRITE)
        val ownedByA = localNote().copy(ownerAccount = account)
        val unowned = localNote(noteId = "h_unowned").copy(ownerAccount = null)

        val underA = MdAnnotationNotices.forBook(
            listOf(pending, pendingB), account, chapters, listOf(ownedByA, unowned), emptyList(), now,
        )
        assertEquals(
            mapOf(
                "h_local1" to MdMarkNotice.Unsynced(MdSyncReason.WAIT_RETRY),
                "h_unowned" to MdMarkNotice.Unsynced(MdSyncReason.WAIT_RETRY),
            ),
            underA.notes,
        )
        val underB = MdAnnotationNotices.forBook(
            listOf(pending, pendingB), "acct-B", chapters, listOf(ownedByA, unowned), emptyList(), now,
        )
        assertEquals("A's mark is not badged for B; the unowned one is visible", setOf("h_unowned"), underB.notes.keys)
    }
}
