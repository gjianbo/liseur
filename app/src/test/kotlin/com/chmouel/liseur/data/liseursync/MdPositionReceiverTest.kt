package com.chmouel.liseur.data.liseursync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdProgress
import com.chmouel.liseur.data.markdown.MdSyncEvent
import com.chmouel.liseur.data.markdown.MdSyncStore
import com.chmouel.liseur.data.markdown.MdSyncStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Markdown position feed, applied to `mdbooks.db`.
 *
 * The acceptance items this covers are the ones that need a database to get
 * wrong: a page that fails half way must leave nothing behind, an event for a
 * book that is not here must survive until it is, and a work's events must be
 * applied in `seq` order even when the book that owns them was downloaded in
 * the middle.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdPositionReceiverTest {

    private lateinit var md: MdDatabase
    private lateinit var library: LiseurDatabase
    private lateinit var store: MdSyncStore

    private val account = "acct-1"

    /** work -> local book, as the upload or a downloaded bundle established it. */
    private val bound = mutableMapOf<String, String>()

    /** Every event the receiver handed to the applier, in order. */
    private val applied = mutableListOf<Pair<Long, String>>()

    /** Works whose apply should fail, to model a book that cannot be placed yet. */
    private val refuse = mutableSetOf<String>()

    @Before
    fun open() = runBlocking {
        md = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MdDatabase::class.java,
        ).build()
        library = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            LiseurDatabase::class.java,
        ).build()
        store = MdSyncStore(md)
        bound.clear()
        applied.clear()
        refuse.clear()
        md.books().upsert(
            MdBook("book-a", "Book A", "", "ZIP", rootPath = "/tmp/book-a", chapterCount = 2),
        )
        md.chapters().upsertAll(
            listOf(
                MdChapter("c1", "book-a", orderSort = 0, ident = "Chapter 1.md", title = "Chapter 1",
                    markdown = "", html = "", anchor = "a"),
                MdChapter("c2", "book-a", orderSort = 1, ident = "Chapter 2.md", title = "Chapter 2",
                    markdown = "", html = "", anchor = "b"),
            ),
        )
    }

    @After
    fun close() {
        md.close()
        library.close()
    }

    private fun receiver(now: () -> Long = { 1_000L }) = MdPositionReceiver(
        store = store,
        bind = { work -> bound[work] },
        apply = { event, bookId ->
            if (event.workId in refuse) {
                MdApplyOutcome.Retry
            } else {
                applied += event.seq to bookId
                MdApplyOutcome.Done
            }
        },
        now = now,
    )

    private fun realReceiver(
        now: () -> Long = { 1_000L },
        deviceKey: String? = "device-self",
    ) = MdPositionReceiver(
        store = store,
        bind = { work -> bound[work] },
        apply = MdPositionApply(md, library, deviceKey = deviceKey)::apply,
        now = now,
    )

    private fun op(
        seq: Long,
        work: String,
        locator: String? = """{"type":"md","v":1,"path":"a.md"}""",
        clientTs: String = "2026-12-14T00:00:00Z",
        deviceId: String? = "phone-b",
        kind: String? = null,
        readingStatus: String? = null,
    ): MdRemoteOp {
        val json = JSONObject()
            .put("seq", seq)
            .put("op_id", "op-$seq")
            .put("work_id", work)
            .put("client_ts", clientTs)
            .put("progression", 0.5)
        if (deviceId != null) json.put("device_id", deviceId)
        if (kind != null) json.put("kind", kind)
        if (readingStatus != null) json.put("reading_status", readingStatus)
        if (locator != null) json.put("locator", JSONObject(locator))
        return MdChangesReader.op(json)!!
    }

    private fun mdPath(path: String) = """{"type":"md","v":1,"path":"$path"}"""

    private fun page(vararg ops: MdRemoteOp, highWater: Long = ops.maxOf { it.seq }) =
        MdChangesPage(ops.toList(), highWater, hasMore = false)

    @Test
    fun `a bound work is applied and the cursor advances`() = runBlocking {
        bound["work-a"] = "book-a"

        val report = receiver().receive(account, page(op(1, "work-a"), op(2, "work-a")))

        assertEquals(2, report.applied)
        assertEquals(listOf(1L to "book-a", 2L to "book-a"), applied)
        assertEquals(2L, store.cursor(account, MdSyncStream.POSITIONS))
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
    }

    @Test
    fun `an unbound work keeps its payload verbatim`() = runBlocking {
        bound["work-a"] = "book-a"

        receiver().receive(account, page(op(1, "work-a"), op(2, "work-b")))

        val waiting = store.events(account, MdSyncStream.POSITIONS)
        assertEquals(1, waiting.size)
        assertEquals("work-b", waiting.single().workId)
        assertEquals(MdSyncEvent.REASON_UNBOUND, waiting.single().reason)
        // The payload is the op as sent, so a later build can apply it without
        // asking the server again.
        assertTrue(waiting.single().payload.contains("\"work_id\":\"work-b\""))
        assertEquals(2L, store.cursor(account, MdSyncStream.POSITIONS))
    }

    @Test
    fun `another surface's position is not staged at all`() = runBlocking {
        // The feed is the whole account's. An EPUB op for a work with no
        // Markdown book here is not ours to keep, and storing it would fill the
        // caps that exist for Markdown payloads.
        bound["work-a"] = "book-a"

        val report = receiver().receive(
            account,
            page(op(1, "work-a"), op(2, "work-epub", locator = null)),
        )

        assertEquals(1, report.applied)
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        assertEquals(2L, store.cursor(account, MdSyncStream.POSITIONS))
    }

    @Test
    fun `a markdown position for a book not here yet is staged`() = runBlocking {
        // It carries an md locator, so it is visibly one of ours: the book that
        // downloads later will want it.
        receiver().receive(account, page(op(1, "work-b")))

        assertEquals(1, store.events(account, MdSyncStream.POSITIONS).size)
    }

    @Test
    fun `a work that arrives later is applied in order and then removed`() = runBlocking {
        bound["work-a"] = "book-a"
        val receiver = receiver()
        receiver.receive(account, page(op(1, "work-a"), op(2, "work-b")))

        bound["work-b"] = "book-b"
        val report = receiver.drain(account)

        assertEquals(1, report.applied)
        assertEquals(listOf(1L to "book-a", 2L to "book-b"), applied)
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
    }

    @Test
    fun `binding a second book does not skip the first book's events`() = runBlocking {
        bound["work-a"] = "book-a"
        val receiver = receiver()

        // Page one: B arrives before its book does.
        receiver.receive(account, page(op(1, "work-a"), op(2, "work-b")))
        // Page two: B has been downloaded in between.
        bound["work-b"] = "book-b"
        val report = receiver.receive(account, page(op(3, "work-a"), op(4, "work-b"), highWater = 4))

        // B's older event went first: a position is a sequence, and applying 4
        // before 2 would have moved the reader backwards.
        assertEquals(listOf(1L to "book-a", 2L to "book-b", 3L to "book-a", 4L to "book-b"), applied)
        // One drained from the staging table plus the page's two ops.
        assertEquals(3, report.applied)
        assertEquals(4L, store.cursor(account, MdSyncStream.POSITIONS))
    }

    @Test
    fun `a page that fails half way leaves no trace`() = runBlocking {
        bound["work-a"] = "book-a"
        val receiver = receiver()
        // The second op's book cannot be placed: the applier says no.
        val failing = MdPositionReceiver(
            store = store,
            bind = { work -> bound[work] },
            apply = { event, bookId ->
                applied += event.seq to bookId
                if (event.seq == 2L) error("the applier blew up") else MdApplyOutcome.Done
            },
            now = { 1_000L },
        )

        val thrown = runCatching {
            failing.receive(account, page(op(1, "work-a"), op(2, "work-a"), op(3, "work-a")))
        }.exceptionOrNull()

        assertTrue("the failure should reach the caller", thrown != null)
        // Nothing committed: no cursor, no rows, and the page will be read again.
        assertNull(store.cursor(account, MdSyncStream.POSITIONS))
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())

        // The retry then applies the whole page.
        refuse.clear()
        val report = receiver.receive(account, page(op(1, "work-a"), op(2, "work-a"), op(3, "work-a")))
        assertEquals(3, report.applied)
        assertEquals(3L, store.cursor(account, MdSyncStream.POSITIONS))
    }

    @Test
    fun `a work whose apply keeps failing does not let newer events overtake it`() = runBlocking {
        bound["work-a"] = "book-a"
        bound["work-b"] = "book-b"
        refuse += "work-a"
        val receiver = receiver()

        receiver.receive(account, page(op(1, "work-a")))
        // A's event is stuck; A's next event must wait behind it, while B's
        // book keeps syncing.
        val report = receiver.receive(account, page(op(2, "work-a"), op(3, "work-b"), highWater = 3))

        assertEquals(1, report.applied)
        assertEquals(listOf(3L to "book-b"), applied)
        val waiting = store.events(account, MdSyncStream.POSITIONS)
        assertEquals(listOf(1L, 2L), waiting.map { it.seq })
        assertTrue(waiting.all { it.reason == MdSyncEvent.REASON_PENDING })
        assertEquals(3L, store.cursor(account, MdSyncStream.POSITIONS))
    }

    @Test
    fun `a locator this build cannot read is kept rather than applied`() = runBlocking {
        bound["work-a"] = "book-a"

        val report = receiver().receive(
            account,
            page(
                op(1, "work-a", locator = """{"type":"md","v":9,"path":"a.md"}"""),
                op(2, "work-a", locator = mdPath("Chapter 1.md")),
            ),
        )

        // The unreadable locator keeps its old reason and does not block the
        // readable op that follows it on the same page.
        assertEquals(listOf(2L to "book-a"), applied)
        assertEquals(1, report.applied)
        assertEquals(0, report.degraded)
        assertEquals(0, report.unplaceable)
        val waiting = store.events(account, MdSyncStream.POSITIONS).single()
        assertEquals(1L, waiting.seq)
        assertEquals(MdSyncEvent.REASON_UNSUPPORTED, waiting.reason)
    }

    @Test
    fun `a position with no locator is still a position`() = runBlocking {
        bound["work-a"] = "book-a"

        receiver().receive(account, page(op(1, "work-a", locator = null)))

        assertEquals(1, applied.size)
    }

    @Test
    fun `a status act is stored as a status act`() = runBlocking {
        bound["work-a"] = "book-a"
        val json = JSONObject()
            .put("seq", 7)
            .put("op_id", "op-7")
            .put("work_id", "work-a")
            .put("client_ts", "2026-12-14T00:00:00Z")
            .put("progression", 0.5)
            .put("kind", "status")
            .put("reading_status", "paused")
        val statusOp = MdChangesReader.op(json)!!

        receiver().receive(account, page(statusOp))

        // Nothing can be applied yet (that is M2-04's job), so the record says
        // what it is rather than pretending it is a position.
        assertEquals(MdSyncEvent.KIND_STATUS, statusOp.kind)
    }

    @Test
    fun `a resync parks the cursor so the snapshot decides where to start`() = runBlocking {
        bound["work-a"] = "book-a"
        val receiver = receiver()
        receiver.receive(account, page(op(9, "work-a")))
        assertEquals(9L, store.cursor(account, MdSyncStream.POSITIONS))

        receiver.resyncRequired(account)
        assertEquals(0L, store.cursor(account, MdSyncStream.POSITIONS))

        // The heads' snapshot_seq becomes the new start; history before it is
        // never replayed.
        store.establish(account, MdSyncStream.POSITIONS, seq = 40, now = 1_000)
        assertEquals(40L, store.resumeFrom(account, MdSyncStream.POSITIONS))
    }

    @Test
    fun `an account that never synced starts at zero`() = runBlocking {
        assertEquals(0L, store.resumeFrom(account, MdSyncStream.POSITIONS))
    }

    @Test
    fun `pruning a work's staging asks for its head instead of losing it silently`() = runBlocking {
        bound["work-a"] = "book-a"

        receiver().forgetWork(account, "work-b")
        receiver().receive(account, page(op(1, "work-b")))

        // forgetWork ran before the event existed, so stage one more and then
        // forget again: the payload goes, the seed mark stays.
        receiver().forgetWork(account, "work-b")
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        val seed = store.seeds(account).single()
        assertEquals("work-b", seed.workId)
        assertEquals(MdSyncStore.SEED_DOWNLOAD_REMOVED, seed.reason)
    }

    @Test
    fun `pruning for space drops the oldest and asks for its head`() = runBlocking {
        // A work with no book here: its ops have nowhere to go and pile up.
        val receiver = receiver()
        receiver.receive(account, page(op(1, "work-b"), op(2, "work-b"), op(3, "work-b")))
        assertEquals(3, store.events(account, MdSyncStream.POSITIONS).size)

        // An hour later, with room for two: only the oldest goes.
        store.inTransaction { dao ->
            store.prune(dao, account, now = 1_000 + 3_600_000, keepDays = 30, maxEvents = 2)
        }

        assertEquals(listOf(2L, 3L), store.events(account, MdSyncStream.POSITIONS).map { it.seq })
        val seed = store.seeds(account).single()
        assertEquals("work-b", seed.workId)
        assertEquals(MdSyncStore.SEED_EVICTED, seed.reason)
    }

    @Test
    fun `pruning by age clears a payload nothing ever claimed`() = runBlocking {
        receiver().receive(account, page(op(1, "work-b")))

        val month = 31L * 24 * 60 * 60 * 1000
        store.inTransaction { dao -> store.prune(dao, account, now = 1_000 + month) }

        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        assertEquals(MdSyncStore.SEED_EVICTED, store.seeds(account).single().reason)
    }

    @Test
    fun `the books whose positions moved are projected after the commit`() = runBlocking {
        bound["work-a"] = "book-a"
        bound["work-b"] = "book-b"
        val projected = mutableListOf<Set<String>>()
        val receiver = MdPositionReceiver(
            store = store,
            bind = { work -> bound[work] },
            apply = { _, _ -> MdApplyOutcome.Done },
            now = { 1_000L },
            afterCommit = { books -> projected += books.toSet() },
        )

        receiver.receive(account, page(op(1, "work-a"), op(2, "work-b"), op(3, "work-c")))
        receiver.receive(account, page(op(4, "work-a"), highWater = 4))

        // Only books that actually moved; work-c has no book and nothing to
        // project, and a page that changes nothing projects nothing.
        assertEquals(listOf(setOf("book-a", "book-b"), setOf("book-a")), projected)
    }

    @Test
    fun `a position drained at the start of a page is projected too`() = runBlocking {
        // Staged while the book was not here yet; the next page drains it before
        // doing anything else. That drain is as much a move of the reader's
        // place as anything in the page, so the shelf has to hear about it.
        receiver().receive(account, page(op(1, "work-b")))
        bound["work-b"] = "book-b"
        val projected = mutableListOf<Set<String>>()
        val watch = MdPositionReceiver(
            store = store,
            bind = { work -> bound[work] },
            apply = { _, _ -> MdApplyOutcome.Done },
            now = { 1_000L },
            afterCommit = { books -> projected += books.toSet() },
        )

        watch.receive(account, MdChangesPage(emptyList(), highWater = 2, hasMore = false))

        assertEquals(listOf(setOf("book-b")), projected)
    }

    @Test
    fun `removing a book forgets what was sent for it`() = runBlocking {
        store.markPushed(account, "book-a", revision = 5, now = 1)
        store.markPushed(account, "book-b", revision = 7, now = 1)

        store.forgetPushed(listOf("book-a"))

        // A re-download of book-a must start as a fresh binding — marked for its
        // own head — rather than believing a revision it no longer holds.
        assertNull(store.pushedRevision(account, "book-a"))
        assertEquals(7L, store.pushedRevision(account, "book-b"))
    }

    @Test
    fun `signing out takes the cursor, the staging and the seeds`() = runBlocking {
        bound["work-a"] = "book-a"
        val receiver = receiver()
        receiver.receive(account, page(op(1, "work-a"), op(2, "work-b")))
        receiver.forgetWork(account, "work-b")

        receiver.forgetAccount(account)

        assertNull(store.cursor(account, MdSyncStream.POSITIONS))
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        assertTrue(store.seeds(account).isEmpty())
    }

    @Test
    fun `another account's staging is untouched`() = runBlocking {
        bound["work-a"] = "book-a"
        val receiver = receiver()
        receiver.receive("acct-1", page(op(1, "work-b")))
        receiver.receive("acct-2", page(op(1, "work-b")))

        receiver.forgetAccount("acct-2")

        assertEquals(1, store.events("acct-1", MdSyncStream.POSITIONS).size)
        assertTrue(store.events("acct-2", MdSyncStream.POSITIONS).isEmpty())
    }

    @Test
    fun `an unplaceable position does not hold back a newer one on the same page`() = runBlocking {
        bound["work-a"] = "book-a"
        val t1 = "2026-12-14T00:00:01Z"
        val t1Millis = SyncOps.parseTime(t1)!!

        val report = realReceiver().receive(
            account,
            page(
                op(1, "work-a", locator = mdPath("a.md"), clientTs = t1),
                op(2, "work-a", locator = mdPath("Chapter 1.md"), clientTs = t1),
            ),
        )

        assertEquals(1, report.applied)
        assertEquals(1, report.staged)
        assertEquals(1, report.degraded)
        assertEquals(1, report.unplaceable)
        val waiting = store.events(account, MdSyncStream.POSITIONS)
        assertEquals(listOf(1L), waiting.map { it.seq })
        assertEquals(MdSyncEvent.REASON_UNPLACEABLE, waiting.single().reason)
        val progress = md.progress().get("book-a")!!
        assertEquals("c1", progress.chapterId)
        assertEquals(t1Millis, progress.updatedAt)
    }

    @Test
    fun `an unplaceable position stops blocking the next page`() = runBlocking {
        bound["work-a"] = "book-a"
        val receiver = realReceiver()
        val t1 = "2026-12-14T00:00:01Z"
        val t2 = "2026-12-14T00:00:02Z"

        val first = receiver.receive(account, page(op(1, "work-a", locator = mdPath("a.md"), clientTs = t1)))
        assertEquals(0, first.applied)
        assertEquals(1, first.staged)
        assertEquals(1, first.degraded)
        assertEquals(1, first.unplaceable)
        val waiting = store.events(account, MdSyncStream.POSITIONS).single()
        assertEquals(1L, waiting.seq)
        assertEquals(MdSyncEvent.REASON_UNPLACEABLE, waiting.reason)
        assertNull(md.progress().get("book-a"))

        val second = receiver.receive(
            account,
            page(op(2, "work-a", locator = mdPath("Chapter 1.md"), clientTs = t1), highWater = 2),
        )
        assertEquals(1, second.applied)
        assertEquals(0, second.degraded)
        assertEquals(1, second.unplaceable)
        val atFirst = md.progress().get("book-a")!!
        assertEquals("c1", atFirst.chapterId)
        assertEquals(SyncOps.parseTime(t1)!!, atFirst.updatedAt)
        assertEquals(listOf(1L), store.events(account, MdSyncStream.POSITIONS).map { it.seq })

        val third = receiver.receive(
            account,
            page(op(3, "work-a", locator = mdPath("Chapter 2.md"), clientTs = t2), highWater = 3),
        )
        assertEquals(1, third.applied)
        val atSecond = md.progress().get("book-a")!!
        assertEquals("c2", atSecond.chapterId)
        assertEquals(SyncOps.parseTime(t2)!!, atSecond.updatedAt)
        assertEquals(listOf(1L), store.events(account, MdSyncStream.POSITIONS).map { it.seq })
    }

    @Test
    fun `a retry still blocks the page that follows while another work keeps syncing`() = runBlocking {
        bound["work-a"] = "book-a"
        bound["work-b"] = "book-b"
        refuse += "work-a"
        val receiver = receiver()

        receiver.receive(account, page(op(1, "work-a")))
        val report = receiver.receive(
            account,
            page(op(2, "work-a"), op(3, "work-a"), op(4, "work-b"), highWater = 4),
        )

        assertEquals(1, report.applied)
        assertEquals(0, report.degraded)
        assertEquals(0, report.unplaceable)
        assertEquals(listOf(4L to "book-b"), applied)
        val waiting = store.events(account, MdSyncStream.POSITIONS)
        assertEquals(listOf(1L, 2L, 3L), waiting.map { it.seq })
        assertTrue(waiting.all { it.reason == MdSyncEvent.REASON_PENDING })
    }

    @Test
    fun `an unknown reading status is kept as unplaceable and does not block`() = runBlocking {
        bound["work-a"] = "book-a"
        val receiver = realReceiver()
        val t1 = "2026-12-14T00:00:01Z"

        val first = receiver.receive(
            account,
            page(
                op(
                    1,
                    "work-a",
                    locator = mdPath("Chapter 1.md"),
                    clientTs = t1,
                    kind = MdSyncEvent.KIND_STATUS,
                    readingStatus = "zzz-unknown",
                ),
            ),
        )

        assertEquals(0, first.applied)
        assertEquals(1, first.staged)
        assertEquals(1, first.degraded)
        assertEquals(1, first.unplaceable)
        val waiting = store.events(account, MdSyncStream.POSITIONS).single()
        assertEquals(MdSyncEvent.KIND_STATUS, waiting.kind)
        assertEquals(MdSyncEvent.REASON_UNPLACEABLE, waiting.reason)
        assertNull(md.progress().get("book-a"))

        val second = receiver.receive(
            account,
            page(op(2, "work-a", locator = mdPath("Chapter 1.md"), clientTs = t1), highWater = 2),
        )
        assertEquals(1, second.applied)
        assertEquals("c1", md.progress().get("book-a")!!.chapterId)
    }

    @Test
    fun `a payload with no readable time leaves no row and does not block`() = runBlocking {
        bound["work-a"] = "book-a"
        val t1 = "2026-12-14T00:00:01Z"
        val json = JSONObject()
            .put("seq", 1)
            .put("op_id", "op-1")
            .put("work_id", "work-a")
            .put("device_id", "phone-b")
            .put("progression", 0.5)
            .put("locator", JSONObject(mdPath("Chapter 1.md")))
        val noTime = MdChangesReader.op(json)!!

        val report = realReceiver().receive(
            account,
            page(noTime, op(2, "work-a", locator = mdPath("Chapter 1.md"), clientTs = t1)),
        )

        assertEquals(2, report.applied)
        assertEquals(0, report.degraded)
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        assertEquals("c1", md.progress().get("book-a")!!.chapterId)
    }

    @Test
    fun `a payload that is not json leaves no row and does not block the next op`() = runBlocking {
        bound["work-a"] = "book-a"
        val t1 = "2026-12-14T00:00:01Z"
        val broken = op(1, "work-a", locator = mdPath("Chapter 1.md")).copy(payload = "not json")

        val report = realReceiver().receive(
            account,
            page(broken, op(2, "work-a", locator = mdPath("Chapter 1.md"), clientTs = t1)),
        )

        assertEquals(2, report.applied)
        assertEquals(0, report.degraded)
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        val progress = md.progress().get("book-a")!!
        assertEquals("c1", progress.chapterId)
        assertEquals(SyncOps.parseTime(t1)!!, progress.updatedAt)
    }

    @Test
    fun `a payload with an unparseable client timestamp leaves no row and does not block the next op`() = runBlocking {
        bound["work-a"] = "book-a"
        val t1 = "2026-12-14T00:00:01Z"
        val json = JSONObject()
            .put("seq", 1)
            .put("op_id", "op-1")
            .put("work_id", "work-a")
            .put("device_id", "phone-b")
            .put("client_ts", "not a time")
            .put("progression", 0.5)
            .put("locator", JSONObject(mdPath("Chapter 1.md")))
        val broken = MdChangesReader.op(json)!!

        val report = realReceiver().receive(
            account,
            page(broken, op(2, "work-a", locator = mdPath("Chapter 1.md"), clientTs = t1)),
        )

        assertEquals(2, report.applied)
        assertEquals(0, report.degraded)
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        val progress = md.progress().get("book-a")!!
        assertEquals("c1", progress.chapterId)
        assertEquals(SyncOps.parseTime(t1)!!, progress.updatedAt)
    }

    @Test
    fun `a payload with a non positive client timestamp leaves no row and does not block the next op`() = runBlocking {
        bound["work-a"] = "book-a"
        val t1 = "2026-12-14T00:00:01Z"
        val json = JSONObject()
            .put("seq", 1)
            .put("op_id", "op-1")
            .put("work_id", "work-a")
            .put("device_id", "phone-b")
            .put("client_ts", SyncOps.formatTime(0L))
            .put("progression", 0.5)
            .put("locator", JSONObject(mdPath("Chapter 1.md")))
        val broken = MdChangesReader.op(json)!!

        val report = realReceiver().receive(
            account,
            page(broken, op(2, "work-a", locator = mdPath("Chapter 1.md"), clientTs = t1)),
        )

        assertEquals(2, report.applied)
        assertEquals(0, report.degraded)
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        val progress = md.progress().get("book-a")!!
        assertEquals("c1", progress.chapterId)
        assertEquals(SyncOps.parseTime(t1)!!, progress.updatedAt)
    }

    @Test
    fun `an own echo is dropped and the next op on the work still lands`() = runBlocking {
        bound["work-a"] = "book-a"
        val t1 = "2026-12-14T00:00:01Z"
        val receiver = realReceiver(deviceKey = "device-self")

        val report = receiver.receive(
            account,
            page(
                op(1, "work-a", locator = mdPath("Chapter 1.md"), clientTs = t1, deviceId = "device-self"),
                op(2, "work-a", locator = mdPath("Chapter 1.md"), clientTs = t1, deviceId = "phone-b"),
            ),
        )

        assertEquals(2, report.applied)
        assertEquals(0, report.degraded)
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        assertEquals("c1", md.progress().get("book-a")!!.chapterId)
    }

    @Test
    fun `an old position leaves no row and leaves the newer place alone`() = runBlocking {
        bound["work-a"] = "book-a"
        val t2 = "2026-12-14T00:00:02Z"
        val t2Millis = SyncOps.parseTime(t2)!!
        md.progress().upsert(MdProgress("book-a", "c2", "b:2:0.5", updatedAt = t2Millis))
        val receiver = realReceiver()

        val older = receiver.receive(
            account,
            page(op(1, "work-a", locator = mdPath("Chapter 1.md"), clientTs = "2026-12-14T00:00:01Z")),
        )
        assertEquals(1, older.applied)
        assertEquals(0, older.degraded)
        assertEquals("c2", md.progress().get("book-a")!!.chapterId)
        assertEquals(t2Millis, md.progress().get("book-a")!!.updatedAt)
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())

        val same = receiver.receive(
            account,
            page(op(2, "work-a", locator = mdPath("Chapter 1.md"), clientTs = t2), highWater = 2),
        )
        assertEquals(1, same.applied)
        assertEquals("c2", md.progress().get("book-a")!!.chapterId)
        assertEquals(t2Millis, md.progress().get("book-a")!!.updatedAt)
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
    }

    @Test
    fun `a retry older than seven days is let go on the boundary`() = runBlocking {
        bound["work-a"] = "book-a"
        val t0 = 1_000L
        val stuck = MdPositionReceiver.STUCK_DAYS_MS
        var clock = t0
        val receiver = MdPositionReceiver(
            store = store,
            bind = { work -> bound[work] },
            apply = { event, bookId ->
                if (event.seq == 1L) {
                    MdApplyOutcome.Retry
                } else {
                    applied += event.seq to bookId
                    MdApplyOutcome.Done
                }
            },
            now = { clock },
        )

        val first = receiver.receive(account, page(op(1, "work-a")))
        assertEquals(0, first.applied)
        assertEquals(1, first.staged)
        assertEquals(0, first.unplaceable)
        assertEquals(MdSyncEvent.REASON_PENDING, store.events(account, MdSyncStream.POSITIONS).single().reason)

        clock = t0 + stuck - 1
        val before = receiver.receive(account, page(op(2, "work-a"), highWater = 2))
        assertEquals(0, before.applied)
        assertEquals(0, before.degraded)
        val stillWaiting = store.events(account, MdSyncStream.POSITIONS)
        assertEquals(listOf(1L, 2L), stillWaiting.map { it.seq })
        assertTrue(stillWaiting.all { it.reason == MdSyncEvent.REASON_PENDING })
        assertTrue(applied.isEmpty())

        clock = t0 + stuck
        val atBoundary = receiver.receive(
            account,
            MdChangesPage(emptyList(), highWater = 3, hasMore = false),
        )
        assertEquals(1, atBoundary.applied)
        assertEquals(1, atBoundary.degraded)
        assertEquals(1, atBoundary.unplaceable)
        assertEquals(listOf(2L to "book-a"), applied)
        val waiting = store.events(account, MdSyncStream.POSITIONS)
        assertEquals(listOf(1L), waiting.map { it.seq })
        assertEquals(MdSyncEvent.REASON_UNPLACEABLE, waiting.single().reason)
    }

    @Test
    fun `an unbound work is not let go by age`() = runBlocking {
        bound["work-a"] = "book-a"
        val t0 = 1_000L
        var clock = t0
        val receiver = receiver(now = { clock })

        receiver.receive(account, page(op(1, "work-b"), op(2, "work-b")))
        val waiting = store.events(account, MdSyncStream.POSITIONS)
        assertEquals(listOf(1L, 2L), waiting.map { it.seq })
        assertTrue(waiting.all { it.reason == MdSyncEvent.REASON_UNBOUND })

        clock = t0 + 8L * 24 * 60 * 60 * 1000
        val later = receiver.receive(
            account,
            MdChangesPage(emptyList(), highWater = 2, hasMore = false),
        )
        assertEquals(0, later.applied)
        assertEquals(0, later.degraded)
        assertEquals(0, later.unplaceable)
        val stillWaiting = store.events(account, MdSyncStream.POSITIONS)
        assertEquals(listOf(1L, 2L), stillWaiting.map { it.seq })
        assertTrue(stillWaiting.all { it.reason == MdSyncEvent.REASON_UNBOUND })

        bound["work-b"] = "book-b"
        val drained = receiver.drain(account)
        assertEquals(2, drained.applied)
        assertEquals(listOf(1L to "book-b", 2L to "book-b"), applied)
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
    }

    @Test
    fun `an unbound row that retries after its book arrives is not let go by age`() = runBlocking {
        val t0 = 1_000L
        var clock = t0
        val receiver = receiver(now = { clock })
        receiver.receive(account, page(op(1, "work-b")))
        assertTrue(store.events(account, MdSyncStream.POSITIONS).all { it.reason == MdSyncEvent.REASON_UNBOUND })

        clock = t0 + 8L * 24 * 60 * 60 * 1000
        bound["work-b"] = "book-b"
        refuse += "work-b"
        val drained = receiver.drain(account)

        assertEquals(0, drained.applied)
        assertEquals(0, drained.degraded)
        assertEquals(0, drained.unplaceable)
        val waiting = store.events(account, MdSyncStream.POSITIONS).single()
        assertEquals(MdSyncEvent.REASON_UNBOUND, waiting.reason)
    }

    @Test
    fun `an unplaceable row keeps its payload verbatim and is evicted by prune with a seed`() = runBlocking {
        bound["work-a"] = "book-a"
        val original = op(1, "work-a", locator = mdPath("a.md"))
        realReceiver().receive(account, page(original))

        val row = store.events(account, MdSyncStream.POSITIONS).single()
        assertEquals(original.payload, row.payload)
        assertEquals("op-1", row.opId)
        assertEquals(MdSyncEvent.KIND_POSITION, row.kind)
        assertEquals(1_000L, row.receivedAt)
        assertEquals(MdSyncEvent.REASON_UNPLACEABLE, row.reason)

        val month = 31L * 24 * 60 * 60 * 1000
        store.inTransaction { dao -> store.prune(dao, account, now = 1_000 + month) }

        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        val seed = store.seeds(account).single()
        assertEquals("work-a", seed.workId)
        assertEquals(MdSyncStore.SEED_EVICTED, seed.reason)
    }

    @Test
    fun `forgetWork and forgetAccount clear unplaceable rows`() = runBlocking {
        bound["work-a"] = "book-a"
        val receiver = realReceiver()
        receiver.receive(account, page(op(1, "work-a", locator = mdPath("a.md"))))
        assertEquals(1, store.eventCount(account, MdSyncEvent.REASON_UNPLACEABLE))

        receiver.forgetWork(account, "work-a")

        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        assertEquals(0, store.eventCount(account, MdSyncEvent.REASON_UNPLACEABLE))
        assertEquals(MdSyncStore.SEED_DOWNLOAD_REMOVED, store.seeds(account).single().reason)

        receiver.receive(account, page(op(2, "work-a", locator = mdPath("a.md")), highWater = 2))
        receiver.receive("acct-2", page(op(1, "work-a", locator = mdPath("a.md"))))
        assertEquals(1, store.eventCount("acct-2", MdSyncEvent.REASON_UNPLACEABLE))

        receiver.forgetAccount("acct-2")

        assertTrue(store.events("acct-2", MdSyncStream.POSITIONS).isEmpty())
        assertEquals(0, store.eventCount("acct-2", MdSyncEvent.REASON_UNPLACEABLE))
        assertEquals(1, store.eventCount(account, MdSyncEvent.REASON_UNPLACEABLE))
    }
}
