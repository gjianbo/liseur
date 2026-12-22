package com.chmouel.liseur.data.liseursync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.markdown.MdSyncStore
import com.chmouel.liseur.data.markdown.MdWireId
import com.chmouel.liseur.data.remote.RemoteCredentials
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * F2 / M3-20 / M3-31: a mark belongs to the liseur-sync account that made or
 * claimed it. Another account does not see it, does not upload it, does not
 * delete it and cannot overwrite it; coming back to its own account restores
 * it, and unowned local marks are claimed by the first account that pushes
 * them.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdAnnotationOwnerTest {

    private lateinit var h: MdAnnotationTestHarness

    @Before
    fun open() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        h = MdAnnotationTestHarness(context)
        h.open()
    }

    @After
    fun close() {
        h.close()
    }

    @Test
    fun `local writes belong to the connected account and visibility follows it`() = runBlocking {
        val repoA = h.repo(account = "acct-A")
        val repoB = h.repo(account = "acct-B")
        val repoNone = h.repo(account = null)

        repoA.saveHighlight("b1", "c1", "One", "passage A", "YELLOW", "r:1:2")
        repoB.saveNote("b1", "c1", "One", "passage B", "body B", "BLUE", "r:10:20")
        repoNone.toggleBookmark("b1", "c1", "One", "ribbon none", "b:2:0.5")
        repoA.toggleBookmark("b1", "c1", "One", "ribbon A", "b:3:0.4")

        val notes = h.md.notes().list("b1").sortedBy { it.noteId }
        assertEquals(2, notes.size)
        assertEquals("acct-A", notes.single { it.selectedText == "passage A" }.ownerAccount)
        assertEquals("acct-B", notes.single { it.selectedText == "passage B" }.ownerAccount)
        val bookmarkA = h.md.bookmarks().list("b1").single { it.text == "ribbon A" }
        val bookmarkNone = h.md.bookmarks().list("b1").single { it.text == "ribbon none" }
        assertEquals("acct-A", bookmarkA.ownerAccount)
        assertNull("a mark made with no account is unowned", bookmarkNone.ownerAccount)

        assertEquals(
            setOf("passage A"),
            repoA.notes("b1", "acct-A").first().map { it.selectedText }.toSet(),
        )
        assertEquals(
            setOf("passage B"),
            repoB.notes("b1", "acct-B").first().map { it.selectedText }.toSet(),
        )
        assertEquals(
            setOf("passage A", "passage B"),
            repoNone.notes("b1", null).first().map { it.selectedText }.toSet(),
        )
        assertEquals(
            setOf("ribbon A", "ribbon none"),
            repoA.bookmarks("b1", "acct-A").first().map { it.text }.toSet(),
        )
        assertEquals(
            setOf("ribbon none"),
            repoB.bookmarks("b1", "acct-B").first().map { it.text }.toSet(),
        )
        assertEquals(
            setOf("ribbon A", "ribbon none"),
            repoNone.bookmarks("b1", null).first().map { it.text }.toSet(),
        )
        assertEquals(
            listOf("passage A"),
            repoA.forChapter("b1", "c1", "acct-A").map { it.selectedText },
        )
        assertEquals(
            listOf("passage B"),
            repoB.forChapter("b1", "c1", "acct-B").map { it.selectedText },
        )
    }

    @Test
    fun `two accounts marking the same passage keep separate rows and toggles`() = runBlocking {
        val repoA = h.repo(account = "acct-A")
        val repoB = h.repo(account = "acct-B")
        repoA.saveHighlight("b1", "c1", "One", "same passage", "YELLOW", "r:1:2")
        repoB.saveHighlight("b1", "c1", "One", "same passage", "PINK", "r:1:2")

        val rows = h.md.notes().list("b1").sortedBy { it.noteId }
        assertEquals(2, rows.size)
        val a = rows.single { it.ownerAccount == "acct-A" }
        val b = rows.single { it.ownerAccount == "acct-B" }
        assertEquals("YELLOW", a.tint)
        assertEquals("PINK", b.tint)
        assertEquals("the first account keeps its local key", "h_${com.chmouel.liseur.data.markdown.MdAnnotationRepository.anchorFor("b1:c1:r:1:2")}", a.noteId)
        assertNotEquals(a.noteId, b.noteId)
        assertNotEquals(a.wireId, b.wireId)
        assertEquals(listOf(a.noteId), h.md.notes().listVisible("b1", "acct-A").map { it.noteId })
        assertEquals(listOf(b.noteId), h.md.notes().listVisible("b1", "acct-B").map { it.noteId })

        // Editing as A updates A's row and keeps its owner.
        repoA.saveHighlight("b1", "c1", "One", "same passage", "GREEN", "r:1:2")
        assertEquals(2, h.md.notes().list("b1").size)
        assertEquals("GREEN", h.md.notes().get(a.noteId)!!.tint)
        assertEquals("acct-A", h.md.notes().get(a.noteId)!!.ownerAccount)
        assertEquals("PINK", h.md.notes().get(b.noteId)!!.tint)

        // Two bookmarks on one place: B's toggle must not delete A's ribbon.
        val anchor = "b:5:0.5"
        repoA.toggleBookmark("b1", "c1", "One", "ribbon A", anchor)
        repoB.toggleBookmark("b1", "c1", "One", "ribbon B", anchor)
        val ribbons = h.md.bookmarks().list("b1")
        assertEquals(2, ribbons.size)
        assertEquals("ribbon A", ribbons.single { it.ownerAccount == "acct-A" }.text)
        assertEquals("ribbon B", ribbons.single { it.ownerAccount == "acct-B" }.text)
        assertNotEquals(
            ribbons.single { it.ownerAccount == "acct-A" }.bookmarkId,
            ribbons.single { it.ownerAccount == "acct-B" }.bookmarkId,
        )
        // B toggling again removes only B's ribbon.
        repoB.toggleBookmark("b1", "c1", "One", "ribbon B", anchor)
        assertEquals(listOf("ribbon A"), h.md.bookmarks().list("b1").map { it.text })
    }

    @Test
    fun `an unowned local mark is claimed by the account that pushes it in the pending transaction`() = runBlocking {
        val note = h.seedNote(noteId = "h_free", selected = "free passage", tint = "YELLOW", ownerAccount = null)
        val wire = note.wireId!!
        h.seedCursor(highWater = 0, nextSince = 0, reconciledAt = h.clock, workId = h.work, workReconciledAt = h.clock)
        h.queue.addLast(h.applied(wire, rev = 1, seq = 7))
        var ownerAtPush: String? = "unset"
        var pendingAtPush: String? = null
        h.beforePush = { _ ->
            runBlocking {
                ownerAtPush = h.md.notes().get("h_free")?.ownerAccount
                pendingAtPush = h.md.annotationSync().syncRow(h.account, wire)?.pendingKind
            }
        }

        val report = h.sync()

        assertEquals(1, report.pushed)
        assertEquals("claimed before the request left", "acct-1", ownerAtPush)
        assertEquals("write", pendingAtPush)
        assertEquals("acct-1", h.md.notes().get("h_free")!!.ownerAccount)
        val row = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(1L, row.rev)
        assertEquals("the other account cannot see a claimed mark", emptyList<String>(), h.md.notes().listVisible("b1", "acct-2").map { it.noteId })
        assertEquals(listOf("h_free"), h.md.notes().listVisible("b1", "acct-1").map { it.noteId })
    }

    @Test
    fun `an unowned mark that cannot be offered stays unowned`() = runBlocking {
        val over = h.seedNote(
            noteId = "n_huge", selected = "passage", note = "x".repeat(16_385),
            kind = "NOTE", tint = "BLUE", ownerAccount = null,
        )
        h.seedCursor(highWater = 0, nextSince = 0, reconciledAt = h.clock, workId = h.work, workReconciledAt = h.clock)

        val report = h.sync()

        assertEquals(0, report.pushed)
        assertTrue(h.pushBodies().isEmpty())
        assertNull("an unsendable mark keeps waiting for a real account", h.md.notes().get(over.noteId)!!.ownerAccount)
    }

    @Test
    fun `account B neither pushes nor deletes account A's marks and B new mark goes only to B`() = runBlocking {
        val a = h.account
        val b = "acct-2"
        h.bind("b1", h.work, h.sha, peer = b)
        val noteA = h.seedNote(noteId = "h_a", selected = "passage a", tint = "YELLOW", ownerAccount = a)
        val bookmarkA = h.seedBookmark(
            bookmarkId = "b_a", anchor = "b:1:0.5", text = "ribbon a",
            wireId = MdWireId.forBookmark(h.device, "b1", "c1", "b:1:0.5"), ownerAccount = a,
        )
        h.seedSyncRow(noteA.wireId!!, rev = 1, seq = 3, acked = h.fp(noteA))
        h.seedSyncRow(bookmarkA.wireId!!, rev = 2, seq = 4, acked = h.fp(bookmarkA))
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workId = h.work, workReconciledAt = h.clock)

        // Leave A: its sync tables go, its marks and ownership stay.
        MdSyncStore(h.md).forgetAccount(a)
        assertEquals(0, h.md.annotationSync().countAccount(a))
        assertEquals(a, h.md.notes().get("h_a")!!.ownerAccount)
        assertEquals(a, h.md.bookmarks().get("b_a")!!.ownerAccount)

        // B's first pass builds its own cursor and touches none of A's marks.
        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":0}"""))
        h.liveSetQueue.addLast(h.json(h.liveBody()))
        h.feedQueue.addLast(h.json(h.changesBody(emptyList(), highWater = 0, nextSince = 0)))
        val firstB = h.sync(accountKey = b)
        assertEquals(0, firstB.pushed)
        assertTrue(h.pushBodies().isEmpty())
        assertTrue(h.deleteRequests().isEmpty())
        assertEquals("B checks the live set of the work it is bound to", 1, h.liveSetRequests().size)
        assertTrue(h.md.annotationSync().syncFor(b).isEmpty())
        assertNotNull(h.md.annotationSync().cursor(b))
        assertTrue(h.md.notes().listVisible("b1", b).isEmpty())
        assertTrue(h.md.bookmarks().listVisible("b1", b).isEmpty())
        assertEquals(listOf("h_a"), h.md.notes().listVisible("b1", a).map { it.noteId })
        assertEquals(listOf("b_a"), h.md.bookmarks().listVisible("b1", a).map { it.bookmarkId })

        // B makes its own highlight.
        h.repo(account = b).saveHighlight("b1", "c1", "One", "passage b", "GREEN", "r:20:30")
        val noteB = h.md.notes().listVisible("b1", b).single()
        assertEquals(b, noteB.ownerAccount)
        val wireB = noteB.wireId!!

        // B's next pass pushes only its own mark.
        h.feedQueue.addLast(h.json(h.changesBody(emptyList(), highWater = 0, nextSince = 0)))
        h.liveSetQueue.addLast(h.json(h.liveBody()))
        h.queue.addLast(h.applied(wireB, rev = 1, seq = 1))
        val secondB = h.sync(accountKey = b)
        assertEquals(1, secondB.pushed)
        val pushedB = JSONObject(h.pushBodies().single()).getJSONArray("annotations")
        assertEquals(1, pushedB.length())
        assertEquals(wireB, pushedB.getJSONObject(0).getString("id"))
        assertFalse("B never posts A's wire id", h.pushBodies().single().contains(noteA.wireId!!))
        assertFalse(h.pushBodies().single().contains(bookmarkA.wireId!!))
        assertEquals(listOf(wireB), h.md.annotationSync().syncFor(b).map { it.wireId })
        assertEquals(a, h.md.notes().get("h_a")!!.ownerAccount)
        assertEquals(a, h.md.bookmarks().get("b_a")!!.ownerAccount)
        assertEquals(listOf(noteA.noteId), h.md.notes().listVisible("b1", a).map { it.noteId })
        assertEquals(listOf(noteB.noteId), h.md.notes().listVisible("b1", b).map { it.noteId })
    }

    @Test
    fun `returning to account A restores its live marks hides B's and keeps a tombstoned one gone`() = runBlocking {
        val a = h.account
        val b = "acct-2"
        h.bind("b1", h.work, h.sha, peer = b)
        val noteA = h.seedNote(noteId = "h_a", selected = "passage a", tint = "YELLOW", ownerAccount = a)
        val bookmarkA = h.seedBookmark(
            bookmarkId = "b_a", anchor = "b:1:0.5", text = "ribbon a",
            wireId = MdWireId.forBookmark(h.device, "b1", "c1", "b:1:0.5"), ownerAccount = a,
        )
        h.seedSyncRow(noteA.wireId!!, rev = 1, seq = 3, acked = h.fp(noteA))
        h.seedSyncRow(bookmarkA.wireId!!, rev = 2, seq = 4, acked = h.fp(bookmarkA))
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workId = h.work, workReconciledAt = h.clock)
        MdSyncStore(h.md).forgetAccount(a)

        // B: fresh pass, then creates one mark of its own.
        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":0}"""))
        h.liveSetQueue.addLast(h.json(h.liveBody()))
        h.feedQueue.addLast(h.json(h.changesBody(emptyList(), highWater = 0, nextSince = 0)))
        h.sync(accountKey = b)
        h.repo(account = b).saveHighlight("b1", "c1", "One", "passage b", "GREEN", "r:20:30")
        val noteB = h.md.notes().listVisible("b1", b).single()
        h.feedQueue.addLast(h.json(h.changesBody(emptyList(), highWater = 0, nextSince = 0)))
        h.liveSetQueue.addLast(h.json(h.liveBody()))
        h.queue.addLast(h.applied(noteB.wireId!!, rev = 1, seq = 1))
        h.sync(accountKey = b)
        val pushesBeforeLeave = h.pushBodies().size
        assertEquals(1, pushesBeforeLeave)

        // Leave B; back to A with a fresh state. A's server still has its
        // note and already tombstoned the ribbon.
        MdSyncStore(h.md).forgetAccount(b)
        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":10}"""))
        h.liveSetQueue.addLast(
            h.json(
                h.liveBody(
                    h.recordJson(
                        id = noteA.wireId!!, rev = 1, seq = 3, workId = h.work,
                        kind = "highlight", path = "chapters/01.md", anchor = "r:1:2",
                        excerpt = "passage a", color = "yellow", editionSha = h.sha,
                        clientTs = MdAnnotationWire.clientTs(noteA.updatedAt * 1000),
                    ),
                ),
            ),
        )
        h.feedQueue.addLast(h.json(h.changesBody(emptyList(), highWater = 10, nextSince = 10)))
        h.queue.addLast(
            h.json(
                """{"results":[{"id":${JSONObject.quote(bookmarkA.wireId!!)},"status":"conflict","server":${
                    h.tombstoneJson(bookmarkA.wireId!!, rev = 2, seq = 24)
                }}]}""",
            ),
        )
        val backA = h.sync(accountKey = a)

        // A sees its note again, not B's mark; the tombstoned ribbon is gone.
        assertEquals(listOf("h_a"), h.md.notes().listVisible("b1", a).map { it.noteId })
        assertTrue(h.md.bookmarks().listVisible("b1", a).isEmpty())
        assertTrue(h.md.bookmarks().list(b).isEmpty())
        assertNull(h.md.annotationSync().syncRow(a, bookmarkA.wireId!!))
        assertNotNull(h.md.annotationSync().syncRow(a, noteA.wireId!!))
        assertNull("B's wire id never enters A's sync table", h.md.annotationSync().syncRow(a, noteB.wireId!!))
        // B's mark is still on disk under B, visible only to B.
        assertEquals(b, h.md.notes().get(noteB.noteId)!!.ownerAccount)
        assertEquals(listOf(noteB.noteId), h.md.notes().listVisible("b1", b).map { it.noteId })
        // A never pushed B's mark back to A's server.
        val pushesAfterA = h.pushBodies().drop(pushesBeforeLeave)
        assertTrue(pushesAfterA.none { it.contains(noteB.wireId!!) })
        assertEquals(listOf(noteA.noteId), h.md.notes().listVisible("b1", a).map { it.noteId })
        assertTrue(backA.pushed >= 0)
    }

    @Test
    fun `an inbound record with the same wire id as another account's row creates a new row for this account`() = runBlocking {
        val a = h.account
        val b = "acct-2"
        h.bind("b1", h.work, h.sha, peer = b)
        h.md.notes().upsert(
            com.chmouel.liseur.data.markdown.MdNote(
                noteId = "n_shared_a", bookId = "b1", chapterId = "c1", anchor = "r:1:2",
                kind = "HIGHLIGHT", selectedText = "A passage", tint = "YELLOW", chapter = "One",
                createdAt = 100, updatedAt = 200, wireId = "legacy.shared", chapterPath = "chapters/01.md",
                ownerAccount = a,
            ),
        )
        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":5}"""))
        h.liveSetQueue.addLast(
            h.json(
                h.liveBody(
                    h.recordJson(
                        id = "legacy.shared", rev = 1, seq = 5, workId = h.work,
                        kind = "highlight", path = "chapters/01.md", anchor = "r:1:2",
                        excerpt = "B passage", color = "green", editionSha = h.sha,
                    ),
                ),
            ),
        )
        h.feedQueue.addLast(h.json(h.changesBody(emptyList(), highWater = 5, nextSince = 5)))

        h.sync(accountKey = b)

        val rows = h.md.notes().list("b1").sortedBy { it.noteId }
        assertEquals(2, rows.size)
        val aRow = rows.single { it.noteId == "n_shared_a" }
        val bRow = rows.single { it.noteId != "n_shared_a" }
        assertEquals("A's row is not overwritten", "A passage", aRow.selectedText)
        assertEquals("YELLOW", aRow.tint)
        assertEquals(a, aRow.ownerAccount)
        assertEquals("B lands its own row for the same wire id", b, bRow.ownerAccount)
        assertEquals("legacy.shared", bRow.wireId)
        assertEquals("B passage", bRow.selectedText)
        assertEquals("GREEN", bRow.tint)
        assertNotEquals(aRow.noteId, bRow.noteId)
        assertEquals(listOf("n_shared_a"), h.md.notes().listVisible("b1", a).map { it.noteId })
        assertEquals(listOf(bRow.noteId), h.md.notes().listVisible("b1", b).map { it.noteId })
        assertEquals(listOf("legacy.shared"), h.md.annotationSync().syncFor(b).map { it.wireId })
    }
}
