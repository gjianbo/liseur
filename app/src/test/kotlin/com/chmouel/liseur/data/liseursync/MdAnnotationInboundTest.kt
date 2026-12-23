package com.chmouel.liseur.data.liseursync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.markdown.MdAnnotationSync as SyncRow
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdSyncEvent
import com.chmouel.liseur.data.markdown.MdSyncStore
import com.chmouel.liseur.data.markdown.MdSyncStream
import com.chmouel.liseur.data.markdown.MdWireId
import com.chmouel.liseur.data.remote.RemoteCredentials
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The inbound half of Markdown annotation sync: first installation (high
 * water, live sets, increments), the two cursor columns, new bindings, the
 * filtered feed and its fallback, landing rules, tombstones, account change,
 * isolation from the position stream, and the runner's early exit.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdAnnotationInboundTest {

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

    private fun idsOf(bookId: String = "b1"): List<String> = runBlocking {
        h.md.notes().list(bookId).map { it.noteId }.sorted()
    }

    // -- M3-15 first installation -----------------------------------------

    @Test
    fun `first installation reads high water then live sets then the increment`() = runBlocking {
        // Probe: carries an annotation that must be ignored, only high_water counts.
        h.feedQueue.addLast(
            h.json(h.changesBody(listOf(h.recordJson(id = "probe-only", rev = 1, seq = 1)), highWater = 10, hasMore = true)),
        )
        // Live sets: what stands now. seq 9 was deleted earlier and is not live.
        h.liveSetQueue.addLast(
            h.json(
                h.liveBody(
                    h.recordJson(id = "mark-a", rev = 1, seq = 3, color = "yellow"),
                    h.recordJson(id = "mark-b", rev = 1, seq = 7, color = "yellow"),
                ),
            ),
        )
        // Increment from the high water: an edit to mark-a and the tombstone of mark-b.
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(
                        h.recordJson(id = "mark-a", rev = 2, seq = 11, color = "pink"),
                        h.tombstoneJson(id = "mark-b", rev = 2, seq = 12),
                    ),
                    highWater = 12,
                    nextSince = 12,
                ),
            ),
        )

        val report = h.sync()

        // Two live records land during reconciliation, then the increment edits one and tombstones the other.
        assertEquals(4, report.pulled)
        val notes = h.md.notes().list("b1")
        assertEquals(listOf("mark-a"), notes.map { it.noteId })
        assertEquals("PINK", notes.single().tint)
        assertNull("the probe's annotations are not adopted", h.md.annotationSync().syncRow(h.account, "probe-only"))
        assertNull("a mark absent from the live set never lands", h.md.annotationSync().syncRow(h.account, "mark-b"))
        val row = h.md.annotationSync().syncRow(h.account, "mark-a")!!
        assertEquals(2L, row.rev)
        assertEquals(11L, row.seq)
        assertEquals(h.fp(notes.single()), row.ackedFingerprint)
        val cursor = h.md.annotationSync().cursor(h.account)!!
        assertEquals(12L, cursor.nextSince)
        assertEquals(12L, cursor.highWater)
        assertEquals(h.clock, cursor.reconciledAt)
        assertNotNull(h.md.annotationSync().work(h.account, h.work))

        val requests = h.snapshot()
        assertEquals(3, requests.size)
        assertEquals("GET", requests[0].method)
        assertEquals("/v1/annotations/changes", requests[0].url.encodedPath)
        assertEquals("0", requests[0].url.queryParameter("since"))
        assertEquals("1", requests[0].url.queryParameter("limit"))
        assertEquals("GET", requests[1].method)
        assertEquals("/v1/works/work-a/annotations", requests[1].url.encodedPath)
        assertEquals("POST", requests[2].method)
        assertEquals("/v1/annotations/changes", requests[2].url.encodedPath)
        assertEquals("10", requests[2].url.queryParameter("since"))
        assertEquals("500", requests[2].url.queryParameter("limit"))
        val workIds = JSONObject(requests[2].body!!.utf8()).getJSONArray("work_ids")
        assertEquals(setOf("work-a"), (0 until workIds.length()).map { workIds.getString(it) }.toSet())
    }

    // -- M3-16 filtered feed and two cursors ------------------------------

    @Test
    fun `the filtered feed is a POST with work ids and pages through has_more`() = runBlocking {
        h.seedCursor(highWater = 50, nextSince = 50, reconciledAt = h.clock, workReconciledAt = h.clock)
        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":60,"next_since":60,"has_more":true}"""))
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(h.recordJson(id = "in-1", rev = 1, seq = 61)),
                    highWater = 70,
                    nextSince = 70,
                ),
            ),
        )
        val report = h.sync()

        assertEquals(1, report.pulled)
        val feeds = h.feedRequests()
        assertEquals(2, feeds.size)
        for (feed in feeds) {
            assertEquals("POST", feed.method)
            assertEquals("/v1/annotations/changes", feed.url.encodedPath)
            assertEquals("500", feed.url.queryParameter("limit"))
            val ids = JSONObject(feed.body!!.utf8()).getJSONArray("work_ids")
            assertEquals(listOf("work-a"), (0 until ids.length()).map { ids.getString(it) })
        }
        assertEquals("50", feeds[0].url.queryParameter("since"))
        assertEquals("60", feeds[1].url.queryParameter("since"))
        assertEquals(listOf("in-1"), idsOf())
        val cursor = h.md.annotationSync().cursor(h.account)!!
        assertEquals(70L, cursor.nextSince)
        assertEquals(70L, cursor.highWater)
        assertEquals(h.clock, cursor.reconciledAt)
    }

    @Test
    fun `next since and high water are separate columns and an empty page falls back to the high water`() = runBlocking {
        h.seedCursor(highWater = 100, nextSince = 50, reconciledAt = h.clock, workReconciledAt = h.clock)
        // No next_since on the response: max(since, high_water). high_water never moves backwards.
        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":80,"has_more":false}"""))
        h.sync()
        var cursor = h.md.annotationSync().cursor(h.account)!!
        assertEquals(80L, cursor.nextSince)
        assertEquals(100L, cursor.highWater)

        // An explicit next_since does not overwrite high_water with its own value.
        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":120,"next_since":85,"has_more":false}"""))
        h.sync()
        cursor = h.md.annotationSync().cursor(h.account)!!
        assertEquals(85L, cursor.nextSince)
        assertEquals(120L, cursor.highWater)
        assertEquals("80", h.feedRequests()[1].url.queryParameter("since"))
    }

    @Test
    fun `has more keeps paging to the cap and the next round resumes`() = runBlocking {
        h.seedCursor(highWater = 50, nextSince = 50, reconciledAt = h.clock, workReconciledAt = h.clock)
        h.feedResponder = { since ->
            h.json("""{"annotations":[],"high_water":${since + 1},"has_more":true,"next_since":${since + 1}}""")
        }
        val first = h.sync()

        assertTrue("still has more after the page cap", first.hasMore)
        assertEquals(200, h.feedRequests().size)
        assertEquals(250L, h.md.annotationSync().cursor(h.account)!!.nextSince)
        assertEquals(250L, h.md.annotationSync().cursor(h.account)!!.highWater)

        h.feedResponder = { _ ->
            h.json("""{"annotations":[],"high_water":300,"has_more":false,"next_since":300}""")
        }
        val second = h.sync()
        assertTrue("the next round finishes", !second.hasMore)
        assertEquals(201, h.feedRequests().size)
        assertEquals("250", h.feedRequests().last().url.queryParameter("since"))
        assertEquals(300L, h.md.annotationSync().cursor(h.account)!!.nextSince)
    }

    // -- M3-17 nothing bound, new binding --------------------------------

    @Test
    fun `no bound book means no annotation request and no cursor`() = runBlocking {
        val fresh = MdAnnotationTestHarness(ApplicationProvider.getApplicationContext())
        fresh.open(bindDefault = false)
        try {
            val pass = fresh.runner().sync(fresh.baseUrl(), RemoteCredentials.Anonymous, fresh.account, null)
            assertTrue(!pass.more)
            assertTrue("nothing is bound, nothing is asked", fresh.requests.isEmpty())
            assertNull(fresh.md.annotationSync().cursor(fresh.account))
            assertNull(fresh.md.sync().cursor(fresh.account, MdSyncStream.POSITIONS.wire))
        } finally {
            fresh.close()
        }
    }

    @Test
    fun `a work bound later reconciles its own live set without resetting the cursor`() = runBlocking {
        h.addBook("b2", "work-b")
        h.seedCursor(highWater = 50, nextSince = 50, reconciledAt = h.clock, workId = "work-a", workReconciledAt = h.clock - 1_000)
        // work-b was bound after the cursor: its live set holds an older record (seq < 50).
        h.liveSetQueue.addLast(
            h.json(h.liveBody(h.recordJson(id = "old-b", rev = 1, seq = 5, workId = "work-b"))),
        )
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(
                        h.recordJson(id = "new-a", rev = 1, seq = 51, workId = "work-a"),
                        h.recordJson(id = "new-b", rev = 1, seq = 52, workId = "work-b"),
                    ),
                    highWater = 52,
                    nextSince = 52,
                ),
            ),
        )

        val report = h.sync()

        assertEquals(3, report.pulled)
        val liveSets = h.liveSetRequests()
        assertEquals("only the new work asks for its live set", 1, liveSets.size)
        assertEquals("/v1/works/work-b/annotations", liveSets[0].url.encodedPath)
        val feeds = h.feedRequests()
        assertEquals("the increment continues from the same place", "50", feeds.single().url.queryParameter("since"))
        val ids = JSONObject(feeds.single().body!!.utf8()).getJSONArray("work_ids")
        assertEquals(setOf("work-a", "work-b"), (0 until ids.length()).map { ids.getString(it) }.toSet())
        assertEquals(listOf("new-a"), idsOf("b1"))
        assertEquals(listOf("new-b", "old-b"), idsOf("b2"))
        val cursor = h.md.annotationSync().cursor(h.account)!!
        assertEquals(52L, cursor.nextSince)
        assertEquals(52L, cursor.highWater)
        assertEquals(h.clock, cursor.reconciledAt)
        assertEquals("the first work's trust is untouched", h.clock - 1_000, h.md.annotationSync().work(h.account, "work-a")!!.reconciledAt)
        assertEquals(h.clock, h.md.annotationSync().work(h.account, "work-b")!!.reconciledAt)
    }

    // -- M3-21 isolation from positions -----------------------------------

    @Test
    fun `annotations neither read nor write the position staging or its cursor`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        val syncStore = MdSyncStore(h.md)
        syncStore.establish(h.account, MdSyncStream.POSITIONS, seq = 3, now = 1)
        val payload = """{"seq":4,"op_id":"op-4","work_id":"work-a","client_ts":"2026-12-14T00:00:00Z","progress":1}"""
        h.md.sync().insertEvent(
            MdSyncEvent(
                accountKey = h.account, stream = MdSyncStream.POSITIONS.wire, seq = 4,
                workId = h.work, opId = "op-4", kind = MdSyncEvent.KIND_POSITION,
                payload = payload, reason = MdSyncEvent.REASON_PENDING, receivedAt = 1,
            ),
        )
        h.repo().saveHighlight("b1", "c1", "One", "the passage", "YELLOW", "r:1:2")
        val wire = h.md.notes().list("b1").single().wireId!!
        h.feedQueue.addLast(h.json(h.changesBody(listOf(h.recordJson(id = "in-from-feed", seq = 11)), highWater = 11, nextSince = 11)))
        h.queue.addLast(h.applied(wire, rev = 1, seq = 12))

        val report = h.sync()

        assertEquals(1, report.pulled)
        assertEquals(1, report.pushed)
        assertEquals(setOf("in-from-feed", wire), h.md.notes().list("b1").map { it.wireId ?: it.noteId }.toSet())
        assertEquals("a blocked position event does not block annotations", 1, h.md.sync().eventCount(h.account))
        val events = syncStore.events(h.account, MdSyncStream.POSITIONS)
        assertEquals(1, events.size)
        assertEquals(4L, events[0].seq)
        assertEquals(payload, events[0].payload)
        assertEquals(MdSyncEvent.REASON_PENDING, events[0].reason)
        assertEquals("positions cursor untouched", 3L, syncStore.resumeFrom(h.account, MdSyncStream.POSITIONS))
        assertEquals("annotation cursor moved only by the annotation feed", 11L, h.md.annotationSync().cursor(h.account)!!.nextSince)
    }

    // -- M3-23 inbound landing --------------------------------------------

    @Test
    fun `a record mixed into the filtered feed for another work is not landed`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(
                        h.recordJson(id = "bound", seq = 11, workId = "work-a"),
                        h.recordJson(id = "stranger", seq = 12, workId = "work-not-bound"),
                    ),
                    highWater = 12,
                    nextSince = 12,
                ),
            ),
        )
        h.sync()

        assertEquals(listOf("bound"), idsOf())
        assertNull(h.md.annotationSync().syncRow(h.account, "stranger"))
    }

    @Test
    fun `a server without the filtered feed falls back to GET and is filtered here`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        h.feedQueue.addLast(MockResponse(code = 405, body = ""))
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(
                        h.recordJson(id = "b-bound", seq = 11, workId = "work-a"),
                        h.recordJson(id = "u-other", seq = 12, workId = "work-b"),
                    ),
                    highWater = 12,
                ),
            ),
        )
        h.sync()

        val feeds = h.feedRequests()
        assertEquals(2, feeds.size)
        assertEquals("POST", feeds[0].method)
        assertEquals(listOf("work-a"), JSONObject(feeds[0].body!!.utf8()).getJSONArray("work_ids").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals("GET", feeds[1].method)
        assertEquals("10", feeds[1].url.queryParameter("since"))
        assertEquals(listOf("b-bound"), idsOf())
        val cursor = h.md.annotationSync().cursor(h.account)!!
        assertEquals(12L, cursor.nextSince)
        assertEquals(12L, cursor.highWater)
    }

    @Test
    fun `the same id twice in one page keeps the higher seq`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(
                        h.recordJson(id = "dup", seq = 11, rev = 1, color = "yellow"),
                        h.recordJson(id = "dup", seq = 14, rev = 2, color = "pink"),
                        h.recordJson(id = "dup", seq = 12, rev = 1, color = "green"),
                    ),
                    highWater = 14,
                    nextSince = 14,
                ),
            ),
        )
        h.sync()

        val notes = h.md.notes().list("b1")
        assertEquals(1, notes.size)
        assertEquals("PINK", notes.single().tint)
        val row = h.md.annotationSync().syncRow(h.account, "dup")!!
        assertEquals(2L, row.rev)
        assertEquals(14L, row.seq)
    }

    @Test
    fun `a pending write is not overwritten by the feed`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        val note = h.seedNote(noteId = "h_pending", anchor = "r:1:2", tint = "GREEN")
        val expected = MdAnnotationWire.item(note, h.work, h.sha, 0, 0, 2, h.device)!!
        h.seedSyncRow(
            wireId = expected.id, rev = 0, seq = 0, acked = null,
            pendingKind = SyncRow.PENDING_WRITE, pendingJson = expected.json,
            pendingRev = 0, pendingFingerprint = expected.fingerprint,
        )
        // The push answer names nobody, so the request stays pending.
        h.queue.addLast(h.pushResults("""{"id":"someone-else","status":"applied","rev":1,"seq":1}"""))
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(h.recordJson(id = expected.id, rev = 2, seq = 11, color = "pink")),
                    highWater = 11,
                    nextSince = 11,
                ),
            ),
        )
        h.sync()

        val local = h.md.notes().byWireId(expected.id)!!
        assertEquals("GREEN", local.tint)
        val row = h.md.annotationSync().syncRow(h.account, expected.id)!!
        assertEquals(SyncRow.PENDING_WRITE, row.pendingKind)
        assertEquals(expected.json, row.pendingJson)
        assertEquals(expected.fingerprint, row.pendingFingerprint)
        assertEquals(0L, row.rev)
        assertEquals(11L, h.md.annotationSync().cursor(h.account)!!.nextSince)
    }

    @Test
    fun `a locally dirty mark is not overwritten by the feed`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        val seeded = h.confirmedHighlight(tint = "YELLOW")
        val wire = seeded.wireId!!
        h.clock += 1_000
        h.repo().recolour(h.md.notes().byWireId(wire)!!, "GREEN")
        h.feedQueue.addLast(
            h.json(h.changesBody(listOf(h.recordJson(id = wire, rev = 2, seq = 12, color = "pink")), highWater = 12, nextSince = 12)),
        )
        // The dirty edit is then offered by the reconcile/push phase.
        h.queue.addLast(h.applied(wire, rev = 2, seq = 13))
        h.sync()

        val local = h.md.notes().byWireId(wire)!!
        assertEquals("the dirty local edit stays", "GREEN", local.tint)
        val sent = JSONObject(h.pushBodies().last()).getJSONArray("annotations").getJSONObject(0)
        assertEquals(1L, sent.getLong("base_rev"))
        assertEquals("green", sent.getString("color"))
        val row = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(2L, row.rev)
        assertEquals(h.fp(local), row.ackedFingerprint)
    }

    @Test
    fun `a page arriving after the account changed is not written and does not move the cursor`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        h.feedQueue.addLast(
            h.json(h.changesBody(listOf(h.recordJson(id = "must-not-land", seq = 11)), highWater = 11, nextSince = 11)),
        )
        h.beforeFeed = { h.ours = false }
        val report = h.sync()

        assertEquals(0, report.pulled)
        assertTrue(h.md.notes().list("b1").isEmpty())
        assertNull(h.md.annotationSync().syncRow(h.account, "must-not-land"))
        val cursor = h.md.annotationSync().cursor(h.account)!!
        assertEquals(10L, cursor.nextSince)
        assertEquals(10L, cursor.highWater)
        assertEquals(1, h.feedRequests().size)
        assertTrue("no reconcile or push after the account changed", h.liveSetRequests().isEmpty())
        assertTrue(h.pushBodies().isEmpty())
    }

    @Test
    fun `a different edition sha on the same work is still accepted`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(h.recordJson(id = "foreign-edition", seq = 11, editionSha = "another-bundle-sha")),
                    highWater = 11,
                    nextSince = 11,
                ),
            ),
        )
        val report = h.sync()

        assertEquals(1, report.pulled)
        val local = h.md.notes().byWireId("foreign-edition")
        assertNotNull(local)
        assertEquals("the record belongs by work id", "c1", local!!.chapterId)
        val row = h.md.annotationSync().syncRow(h.account, "foreign-edition")!!
        assertEquals(h.fp(local), row.ackedFingerprint)
    }

    @Test
    fun `a mark whose chapter path is unknown here lands pending relocation and its tombstone removes it`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(h.recordJson(id = "ghost", seq = 11, path = "missing/ghost.md", anchor = "r:1:2", excerpt = "far away")),
                    highWater = 11,
                    nextSince = 11,
                ),
            ),
        )
        h.sync()

        val local = h.md.notes().byWireId("ghost")
        assertNotNull("the row still lands", local)
        assertEquals("", local!!.chapterId)
        assertNull(local.chapter)
        assertEquals("missing/ghost.md", local.chapterPath)
        assertEquals("ghost", local.noteId)
        assertEquals("far away", local.selectedText)
        assertEquals("r:1:2", local.anchor)
        val row = h.md.annotationSync().syncRow(h.account, "ghost")!!
        assertEquals(1L, row.rev)
        assertEquals(11L, row.seq)
        assertEquals(h.fp(local), row.ackedFingerprint)

        // Its tombstone deletes it by wire id, whatever its chapter id is.
        h.feedQueue.addLast(
            h.json(h.changesBody(listOf(h.tombstoneJson(id = "ghost", rev = 2, seq = 12)), highWater = 12, nextSince = 12)),
        )
        h.sync()
        assertNull(h.md.notes().byWireId("ghost"))
        assertNull(h.md.annotationSync().syncRow(h.account, "ghost"))

        // A repeated tombstone is idempotent.
        h.feedQueue.addLast(
            h.json(h.changesBody(listOf(h.tombstoneJson(id = "ghost", rev = 3, seq = 13)), highWater = 13, nextSince = 13)),
        )
        val repeated = h.sync()
        assertEquals(0, repeated.pulled)
        assertNull(h.md.notes().byWireId("ghost"))
        assertNull(h.md.annotationSync().syncRow(h.account, "ghost"))
    }

    @Test
    fun `inbound rows take the wire id as primary key with deterministic fallback on collision`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        // Local rows already occupying the ids the server is about to send.
        h.md.notes().upsert(
            MdNote(
                noteId = "remote-note", bookId = "b1", chapterId = "c1", anchor = "r:9:9",
                kind = "HIGHLIGHT", selectedText = "local", tint = "YELLOW", createdAt = 1, updatedAt = 1,
            ),
        )
        h.md.bookmarks().upsert(
            MdBookmark(
                bookId = "b1", chapterId = "c1", anchor = "b:9:0.5", createdAt = 1,
                text = "local ribbon", bookmarkId = "remote-mark",
            ),
        )
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(
                        h.recordJson(id = "remote-note", seq = 11, rev = 1, excerpt = "hi", color = "blue", anchor = "r:1:2"),
                        h.recordJson(id = "remote-mark", seq = 12, rev = 1, kind = "bookmark", anchor = "b:1:0.5", excerpt = "ribbon", color = null),
                        h.recordJson(id = "fresh-mark", seq = 13, rev = 1, kind = "bookmark", anchor = "b:2:0.5", path = "chapters/02.md", excerpt = "ribbon two", color = null),
                    ),
                    highWater = 13,
                    nextSince = 13,
                ),
            ),
        )
        val report = h.sync()
        assertEquals(3, report.pulled)

        // The local rows are untouched and the inbound ones took the w- / b2- names.
        assertEquals(2, h.md.notes().list("b1").size)
        assertEquals("local", h.md.notes().get("remote-note")!!.selectedText)
        val inboundNote = h.md.notes().byWireId("remote-note")!!
        assertEquals("w-remote-note", inboundNote.noteId)
        assertEquals("HIGHLIGHT", inboundNote.kind)
        assertEquals("hi", inboundNote.selectedText)
        assertEquals("BLUE", inboundNote.tint)
        assertEquals("r:1:2", inboundNote.anchor)
        assertEquals("c1", inboundNote.chapterId)
        assertEquals("One", inboundNote.chapter)
        assertEquals("chapters/01.md", inboundNote.chapterPath)

        val inboundBookmark = h.md.bookmarks().byWireId("remote-mark")!!
        assertEquals("b2-remote-mark", inboundBookmark.bookmarkId)
        assertEquals("ribbon", inboundBookmark.text)
        assertEquals("b:1:0.5", inboundBookmark.anchor)
        assertEquals("c1", inboundBookmark.chapterId)
        assertEquals("One", inboundBookmark.chapter)
        assertEquals("local ribbon", h.md.bookmarks().get("remote-mark")!!.text)

        val fresh = h.md.bookmarks().get("fresh-mark")!!
        assertEquals("fresh-mark", fresh.wireId)
        assertEquals("c2", fresh.chapterId)
        assertEquals("Two", fresh.chapter)
        assertEquals("chapters/02.md", fresh.chapterPath)
        assertEquals(MdAnnotationWire.micros("2026-12-20T00:00:10.000000Z") / 1000L, fresh.createdAt)
        assertEquals(3, h.md.bookmarks().list("b1").size)

        for (wire in listOf("remote-note", "remote-mark", "fresh-mark")) {
            val row = h.md.annotationSync().syncRow(h.account, wire)
            assertNotNull("sync row for $wire", row)
            assertEquals(1L, row!!.rev)
            assertNull(row.pendingKind)
        }
        assertEquals(h.fp(inboundNote), h.md.annotationSync().syncRow(h.account, "remote-note")!!.ackedFingerprint)
        assertEquals(h.fp(inboundBookmark), h.md.annotationSync().syncRow(h.account, "remote-mark")!!.ackedFingerprint)
        assertEquals(h.fp(fresh), h.md.annotationSync().syncRow(h.account, "fresh-mark")!!.ackedFingerprint)
    }

    @Test
    fun `inbound timestamps keep milliseconds and acked is recomputed from the landed row`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        val clientTs = "2026-12-20T00:00:10.123456Z"
        val micros = MdAnnotationWire.micros(clientTs)
        h.feedQueue.addLast(
            h.json(h.changesBody(listOf(h.recordJson(id = "ts-mark", seq = 11, clientTs = clientTs)), highWater = 11, nextSince = 11)),
        )
        h.sync()

        val landed = h.md.notes().byWireId("ts-mark")!!
        assertEquals(micros / 1000L, landed.updatedAt)
        assertEquals(micros / 1000L, landed.createdAt)
        val expected = MdAnnotationWire.fingerprint(landed, h.work, 0, 2)
        assertEquals(expected, h.md.annotationSync().syncRow(h.account, "ts-mark")!!.ackedFingerprint)

        h.sync()
        assertTrue("landed row reads as acknowledged, not dirty", h.pushBodies().isEmpty())
    }

    @Test
    fun `a local mark sharing the wire id with no sync row adopts the server rev without losing its words`() = runBlocking {
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        val local = h.seedNote(noteId = "shared-local", anchor = "r:1:2", selected = "my words", tint = "GREEN", wireId = "shared-id")
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(h.recordJson(id = "shared-id", rev = 3, seq = 12, color = "pink", excerpt = "their words")),
                    highWater = 12,
                    nextSince = 12,
                ),
            ),
        )
        h.queue.addLast(h.applied("shared-id", rev = 4, seq = 15))
        val report = h.sync()

        assertEquals(1, report.pulled)
        assertEquals(1, report.pushed)
        val kept = h.md.notes().byWireId("shared-id")!!
        assertEquals("shared-local", kept.noteId)
        assertEquals("GREEN", kept.tint)
        assertEquals("my words", kept.selectedText)
        val sent = JSONObject(h.pushBodies().single()).getJSONArray("annotations").getJSONObject(0)
        assertEquals("shared-id", sent.getString("id"))
        assertEquals("the rev learned from the server is the base", 3L, sent.getLong("base_rev"))
        assertEquals("green", sent.getString("color"))
        assertEquals("my words", sent.getString("excerpt"))
        val row = h.md.annotationSync().syncRow(h.account, "shared-id")!!
        assertEquals(4L, row.rev)
        assertEquals(15L, row.seq)
        assertEquals(h.fp(kept), row.ackedFingerprint)
        assertEquals(h.fp(local), h.fp(kept))
    }

    // -- M3-20 forget and a new account -----------------------------------

    @Test
    fun `after the account is forgotten a new account sees none of its old marks and pushes none of them`() = runBlocking {
        h.seedCursor()
        val seeded = h.confirmedHighlight(tint = "YELLOW", ownerAccount = h.account)
        val wire = seeded.wireId!!
        h.bind("b1", h.work, h.sha, peer = "acct-2")
        MdSyncStore(h.md).forgetAccount(h.account)

        assertTrue(h.md.annotationSync().syncFor(h.account).isEmpty())
        assertNull(h.md.annotationSync().cursor(h.account))
        assertTrue(h.md.annotationSync().works(h.account).isEmpty())
        assertNotNull("the marks themselves stay", h.md.notes().byWireId(wire))
        assertEquals("and keep their owner", h.account, h.md.notes().get("h_confirmed")!!.ownerAccount)

        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":0}"""))
        h.liveSetQueue.addLast(h.json(h.liveBody()))
        h.feedQueue.addLast(h.json(h.changesBody(emptyList(), highWater = 0, nextSince = 0)))
        val report = h.sync(accountKey = "acct-2")

        assertEquals("the new account pushes nothing it does not own", 0, report.pushed)
        assertTrue("no push carries the old account's wire id", h.pushBodies().isEmpty())
        assertTrue(h.deleteRequests().isEmpty())
        assertTrue("the new account's sync table has no old marks", h.md.annotationSync().syncFor("acct-2").isEmpty())
        assertNotNull("the new account builds its own cursor", h.md.annotationSync().cursor("acct-2"))
        assertTrue("the old marks are not visible to the new account", h.md.notes().listVisible("b1", "acct-2").isEmpty())
        assertEquals(listOf("h_confirmed"), h.md.notes().listVisible("b1", h.account).map { it.noteId })
        assertTrue("the old account keeps no sync rows", h.md.annotationSync().syncFor(h.account).isEmpty())
        assertNull(h.md.annotationSync().cursor(h.account))
    }

    // -- M3-19 runner early exit and M3 pass aggregation -------------------

    @Test
    fun `a pending write survives download removal and the runner settles it with nothing bound`() = runBlocking {
        h.seedCursor()
        h.repo().saveHighlight("b1", "c1", "One", "the passage", "YELLOW", "r:1:2")
        val wire = h.md.notes().list("b1").single().wireId!!
        h.queue.addLast(MockResponse(code = 500, body = ""))
        h.sync()
        val pendingJson = h.md.annotationSync().syncRow(h.account, wire)!!.pendingJson
        assertNotNull(pendingJson)
        assertEquals(SyncRow.PENDING_WRITE, h.md.annotationSync().syncRow(h.account, wire)!!.pendingKind)

        h.forgetBooks("b1")
        assertNull(h.md.books().get("b1"))
        assertTrue(h.md.chapters().list("b1").isEmpty())
        assertEquals("the mark stays", 1, h.md.notes().list("b1").size)
        val before = h.snapshot().size

        h.queue.addLast(h.applied(wire, rev = 1, seq = 5))
        val pass = h.runner().sync(h.baseUrl(), RemoteCredentials.Anonymous, h.account, null)

        assertTrue(!pass.more)
        assertEquals(1, pass.annotationsPushed)
        assertEquals(0, pass.annotationsPulled)
        val sent = h.snapshot().drop(before)
        assertEquals("only the pending write is replayed", 1, sent.size)
        assertEquals("POST", sent[0].method)
        assertEquals("/v1/annotations", sent[0].url.encodedPath)
        assertEquals("the stored bytes, unchanged", MdAnnotationWire.batchBodyOf(listOf(pendingJson!!)), sent[0].body!!.utf8())
        val row = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(1L, row.rev)
        assertEquals(5L, row.seq)
        assertNull(row.pendingKind)
        assertNotNull(row.ackedFingerprint)
        assertEquals(1, h.md.notes().list("b1").size)
        assertEquals("no cursor was created or moved", 10L, h.md.annotationSync().cursor(h.account)!!.nextSince)
    }

    @Test
    fun `a pending delete survives download removal and the runner finishes it with nothing bound`() = runBlocking {
        h.seedCursor()
        val seeded = h.confirmedHighlight()
        val wire = seeded.wireId!!
        h.repo().deleteNote(seeded.noteId)
        h.queue.addLast(MockResponse(code = 500, body = ""))
        h.sync()
        assertNull(h.md.notes().byWireId(wire))
        val pending = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(SyncRow.PENDING_DELETE, pending.pendingKind)
        assertEquals(1L, pending.pendingRev)

        h.forgetBooks("b1")
        assertTrue(h.md.chapters().list("b1").isEmpty())
        val before = h.snapshot().size
        h.queue.addLast(h.deleteApplied(wire, rev = 2, seq = 9))
        val pass = h.runner().sync(h.baseUrl(), RemoteCredentials.Anonymous, h.account, null)

        assertEquals(1, pass.annotationsPushed)
        val sent = h.snapshot().drop(before)
        assertEquals(1, sent.size)
        assertEquals("DELETE", sent[0].method)
        assertEquals("/v1/annotations/$wire", sent[0].url.encodedPath)
        assertEquals("1", sent[0].url.queryParameter("rev"))
        assertNull(h.md.annotationSync().syncRow(h.account, wire))
        assertTrue(h.md.notes().list("b1").isEmpty())
    }

    @Test
    fun `a book-scoped run narrows reconcile push and deletes but pulls the whole account`() = runBlocking {
        h.addBook("b2", "work-b")
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workId = "work-a", workReconciledAt = h.clock)
        h.md.annotationSync().putWork(com.chmouel.liseur.data.markdown.MdAnnotationWork(h.account, "work-b", h.clock))
        val noteA = h.seedNote(noteId = "h_a", bookId = "b1", chapterId = "c1", anchor = "r:1:2", selected = "passage a")
        val noteB = h.seedNote(noteId = "h_b", bookId = "b2", chapterId = "c1_b2", anchor = "r:1:2", selected = "passage b")
        h.pushResponder = h.autoApplied(rev = 1)
        // The feed is account-wide even on a book-scoped run.
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(h.recordJson(id = "feed-b", seq = 11, workId = "work-b")),
                    highWater = 11,
                    nextSince = 11,
                ),
            ),
        )

        val scoped = h.sync(onlyBookUrl = MdShelfBridge.urlFor("b1"))

        assertEquals(1, scoped.pulled)
        assertEquals(1, scoped.pushed)
        val feed = h.feedRequests().single()
        val workIds = JSONObject(feed.body!!.utf8()).getJSONArray("work_ids")
        assertEquals(setOf("work-a", "work-b"), (0 until workIds.length()).map { workIds.getString(it) }.toSet())
        assertEquals("only the scoped work reconciles", listOf("/v1/works/work-a/annotations"), h.liveSetRequests().map { it.url.encodedPath })
        val sent = JSONObject(h.pushBodies().single()).getJSONArray("annotations")
        assertEquals(1, sent.length())
        assertEquals(noteA.wireId, sent.getJSONObject(0).getString("id"))
        assertEquals(11L, h.md.annotationSync().cursor(h.account)!!.nextSince)
        assertNotNull(h.md.annotationSync().syncRow(h.account, noteA.wireId!!))
        assertNull("the other book's dirty mark waits", h.md.annotationSync().syncRow(h.account, noteB.wireId!!))
        assertNotNull("the feed still landed on the other book", h.md.notes().byWireId("feed-b"))

        // A full round now offers the other book's mark.
        h.sync()
        assertEquals(2, h.pushBodies().size)
        val second = JSONObject(h.pushBodies().last()).getJSONArray("annotations").getJSONObject(0)
        assertEquals(noteB.wireId, second.getString("id"))
        assertNotNull(h.md.annotationSync().syncRow(h.account, noteB.wireId!!))
    }

    @Test
    fun `a book-scoped signal for an unbound book still pulls the account feed but pushes nothing`() = runBlocking {
        h.addBook("b2", "work-b")
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workId = "work-a", workReconciledAt = h.clock)
        h.md.annotationSync().putWork(com.chmouel.liseur.data.markdown.MdAnnotationWork(h.account, "work-b", h.clock))
        val noteA = h.seedNote(noteId = "h_a", bookId = "b1", chapterId = "c1", anchor = "r:1:2", selected = "passage a")
        val noteB = h.seedNote(noteId = "h_b", bookId = "b2", chapterId = "c1_b2", anchor = "r:1:2", selected = "passage b")
        // The position stream is account-wide too: a synced cursor reads its
        // feed even when the signal names a book that is not bound here.
        val positions = MdSyncStore(h.md)
        positions.establish(h.account, MdSyncStream.POSITIONS, seq = 10, now = 1)
        positions.markBaseline(h.account, 1)
        positions.seedIfUnwritten(h.account, "b1", 1)
        positions.seedIfUnwritten(h.account, "b2", 1)
        h.queue.addLast(h.json("""{"ops":[],"high_water":10,"has_more":false}"""))
        h.feedQueue.addLast(
            h.json(
                h.changesBody(
                    listOf(h.recordJson(id = "feed-b", seq = 12, workId = "work-b")),
                    highWater = 12,
                    nextSince = 12,
                ),
            ),
        )

        // A book-scoped signal whose book has no binding at all.
        val pass = h.runner().sync(
            h.baseUrl(),
            RemoteCredentials.Anonymous,
            h.account,
            null,
            onlyBookUrl = MdShelfBridge.urlFor("b_unbound"),
        )

        // The annotation feed is account-wide even when the signal's book is not bound.
        assertEquals(1, pass.annotationsPulled)
        assertEquals(0, pass.annotationsPushed)
        assertEquals(1, h.feedRequests().size)
        assertEquals("POST", h.feedRequests().single().method)
        assertEquals("10", h.feedRequests().single().url.queryParameter("since"))
        val cursor = h.md.annotationSync().cursor(h.account)!!
        assertEquals(12L, cursor.nextSince)
        assertEquals(12L, cursor.highWater)
        assertNotNull("the feed still lands on a bound work", h.md.notes().byWireId("feed-b"))

        // With an empty scope neither book reconciles, pushes or deletes.
        assertTrue(h.liveSetRequests().isEmpty())
        assertTrue(h.pushBodies().isEmpty())
        assertTrue(h.deleteRequests().isEmpty())
        assertNull(h.md.annotationSync().syncRow(h.account, noteA.wireId!!))
        assertNull(h.md.annotationSync().syncRow(h.account, noteB.wireId!!))
        // The position pass read the account feed once and, with nothing bound
        // to this signal, uploaded nothing.
        assertTrue(h.snapshot().all {
            it.url.encodedPath.startsWith("/v1/annotations") || it.url.encodedPath == "/v1/changes"
        })
        assertTrue(h.snapshot().none { it.url.encodedPath == "/v1/ops" })
    }

    @Test
    fun `a bookmark tombstoned while the book was removed is swept when the same edition is downloaded again`() = runBlocking {
        // 1. A finished sync: two acknowledged notes and one acknowledged ribbon
        // on this device, with the account cursor already at 24.
        val noteA = h.seedNote(
            noteId = "n_first", bookId = "b1", chapterId = "c1", anchor = "r:1:2",
            selected = "passage one", note = "body one", kind = "NOTE", tint = "BLUE",
            updatedAt = h.clock - 1_000, createdAt = h.clock - 1_000,
        )
        val noteB = h.seedNote(
            noteId = "h_second", bookId = "b1", chapterId = "c2", anchor = "r:5:9",
            selected = "passage two", note = "body two", kind = "NOTE", tint = "YELLOW",
            updatedAt = h.clock - 1_000, createdAt = h.clock - 1_000,
        )
        val bookmark = h.seedBookmark(
            bookmarkId = "b_local", bookId = "b1", chapterId = "c1", anchor = "b:1:0.5",
            text = "是跳回章节开头。", createdAt = h.clock - 1_000,
            wireId = MdWireId.forBookmark(h.device, "b1", "c1", "b:1:0.5"),
            chapterPath = "chapters/01.md",
        )
        val oldReconciled = h.clock - 2_000
        h.seedCursor(
            highWater = 24, nextSince = 24, reconciledAt = h.clock,
            workId = h.work, workReconciledAt = oldReconciled,
        )
        h.seedSyncRow(noteA.wireId!!, rev = 1, seq = 5, acked = h.fp(noteA))
        h.seedSyncRow(noteB.wireId!!, rev = 1, seq = 6, acked = h.fp(noteB))
        h.seedSyncRow(bookmark.wireId!!, rev = 1, seq = 4, acked = h.fp(bookmark))
        assertEquals(3, h.md.annotationSync().syncFor(h.account).size)

        // 2. Remove the download: book/chapters gone, marks and sync rows kept.
        h.forgetBooks("b1")
        assertNull(h.md.books().get("b1"))
        assertTrue(h.md.chapters().list("b1").isEmpty())
        assertEquals(2, h.md.notes().list("b1").size)
        assertEquals(1, h.md.bookmarks().list("b1").size)
        assertEquals(3, h.md.annotationSync().syncFor(h.account).size)

        // 3. While it is absent another device deletes the ribbon (tombstone
        // seq 24), and the account cursor is already at 24/24: a sync while
        // the work was unbound moved it past the tombstone without seeing it.
        // The old work row still claims a recent reconciliation.
        assertEquals(oldReconciled, h.md.annotationSync().work(h.account, h.work)!!.reconciledAt)
        assertEquals(24L, h.md.annotationSync().cursor(h.account)!!.nextSince)

        // 4. The same edition is downloaded again: same book id and chapters,
        // with a fresh md_book.imported_at later than the old reconciled_at.
        val importedAt = h.clock + 1_000
        h.reimportBook("b1", importedAt = importedAt)
        // Time moves on before the next sync, as it does on a phone.
        h.clock = importedAt + 1_000
        assertEquals(1, h.md.books().list().count { it.bookId == "b1" })
        assertEquals(2, h.md.chapters().list("b1").size)
        assertEquals(importedAt, h.md.books().get("b1")!!.importedAt)
        assertEquals(2, h.md.notes().list("b1").size)
        assertEquals(1, h.md.bookmarks().list("b1").size)

        // 5. The next sync must not trust the stale reconciliation: the live
        // set is asked, contains both notes and no ribbon, and the absent
        // ribbon is swept from md_bookmark and md_annotation_sync.
        h.liveSetQueue.addLast(
            h.json(
                h.liveBody(
                    h.recordJson(
                        id = noteA.wireId!!, rev = 1, seq = 5, workId = h.work,
                        kind = "highlight", path = "chapters/01.md", anchor = "r:1:2",
                        excerpt = "passage one", color = "blue", body = "body one", editionSha = h.sha,
                    ),
                    h.recordJson(
                        id = noteB.wireId!!, rev = 1, seq = 6, workId = h.work,
                        kind = "highlight", path = "chapters/02.md", anchor = "r:5:9",
                        excerpt = "passage two", color = "yellow", body = "body two", editionSha = h.sha,
                    ),
                ),
            ),
        )
        val report = h.sync()

        assertEquals(0, report.pushed)
        assertEquals(1, h.liveSetRequests().size)
        assertEquals("/v1/works/${h.work}/annotations", h.liveSetRequests().single().url.encodedPath)
        assertTrue("no local delete is sent for an absent, already tombstoned mark", h.deleteRequests().isEmpty())
        assertTrue("nothing is pushed while every kept mark is already acked", h.pushBodies().isEmpty())

        // The deleted ribbon is gone locally and its sync row with it.
        assertTrue(h.md.bookmarks().list("b1").isEmpty())
        assertNull(h.md.annotationSync().syncRow(h.account, bookmark.wireId!!))

        // Both notes are kept, unchanged in count and identity; no duplicates.
        val notes = h.md.notes().list("b1")
        assertEquals(2, notes.size)
        assertEquals(setOf(noteA.noteId, noteB.noteId), notes.map { it.noteId }.toSet())
        assertNotNull(h.md.annotationSync().syncRow(h.account, noteA.wireId!!))
        assertNotNull(h.md.annotationSync().syncRow(h.account, noteB.wireId!!))
        assertEquals(2, h.md.annotationSync().syncFor(h.account).size)

        // The trust period starts again from the reconciliation that happened.
        assertEquals(h.clock, h.md.annotationSync().work(h.account, h.work)!!.reconciledAt)
        h.sync()
        assertEquals("a quiet follow-up round trusts the fresh reconciliation", 1, h.liveSetRequests().size)
        assertEquals(setOf(noteA.noteId, noteB.noteId), h.md.notes().list("b1").map { it.noteId }.toSet())
        assertTrue(h.md.bookmarks().list("b1").isEmpty())
    }

    @Test
    fun `a failed annotation feed is reported by the Markdown runner`() = runBlocking {
        h.queue.addLast(h.json("""{"ops":[],"snapshot_seq":1}"""))
        h.queue.addLast(h.json("""{"ops":[],"high_water":1,"has_more":false}"""))
        h.seedCursor(highWater = 10, nextSince = 10, reconciledAt = h.clock, workReconciledAt = h.clock)
        h.feedQueue.addLast(MockResponse(code = 503, body = "{}"))

        val pass = h.runner().sync(h.baseUrl(), RemoteCredentials.Anonymous, h.account, null)

        assertNotNull(pass.annotationFailure)
        assertEquals(10L, h.md.annotationSync().cursor(h.account)?.nextSince)
    }

    @Test
    fun `the runner runs positions first then annotations and aggregates both reports`() = runBlocking {
        h.repo().saveHighlight("b1", "c1", "One", "the passage", "YELLOW", "r:1:2")
        val localNote = h.md.notes().list("b1").single()
        val wire = localNote.wireId!!
        // The position pass: heads snapshot, then the feed from its sequence.
        h.queue.addLast(h.json("""{"ops":[],"furthest":[],"furthest_floors":{},"snapshot_seq":0}"""))
        h.queue.addLast(h.json("""{"ops":[],"high_water":0,"has_more":false,"furthest_floors":{}}"""))
        // The annotation pass: high water probe, live set, increment, then push.
        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":0}"""))
        h.liveSetQueue.addLast(h.json(h.liveBody(h.recordJson(id = "runner-in", rev = 1, seq = 1))))
        h.feedQueue.addLast(h.json(h.changesBody(emptyList(), highWater = 1, nextSince = 1)))
        h.queue.addLast(h.applied(wire, rev = 1, seq = 2))

        val pass = h.runner().sync(h.baseUrl(), RemoteCredentials.Anonymous, h.account, null)

        assertTrue(!pass.more)
        assertEquals(1, pass.annotationsPulled)
        assertEquals(1, pass.annotationsPushed)
        assertEquals(listOf("runner-in", localNote.noteId).sorted(), h.md.notes().list("b1").map { it.noteId }.sorted())
        assertEquals(1L, h.md.annotationSync().cursor(h.account)!!.nextSince)
        val targets = h.snapshot().map { "${it.method} ${it.url.encodedPath}" }
        assertEquals("/v1/heads", h.snapshot()[0].url.encodedPath)
        assertEquals("/v1/changes", h.snapshot()[1].url.encodedPath)
        assertEquals(
            listOf(
                "GET /v1/heads",
                "GET /v1/changes",
                "GET /v1/annotations/changes",
                "GET /v1/works/work-a/annotations",
                "POST /v1/annotations/changes",
                "POST /v1/annotations",
            ),
            targets,
        )
    }
}
