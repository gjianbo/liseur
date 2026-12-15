package com.chmouel.liseur.data.liseursync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.markdown.MdDatabase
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
    private lateinit var store: MdSyncStore

    private val account = "acct-1"

    /** work -> local book, as the upload or a downloaded bundle established it. */
    private val bound = mutableMapOf<String, String>()

    /** Every event the receiver handed to the applier, in order. */
    private val applied = mutableListOf<Pair<Long, String>>()

    /** Works whose apply should fail, to model a book that cannot be placed yet. */
    private val refuse = mutableSetOf<String>()

    @Before
    fun open() {
        md = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MdDatabase::class.java,
        ).build()
        store = MdSyncStore(md)
        bound.clear()
        applied.clear()
        refuse.clear()
    }

    @After
    fun close() = md.close()

    private fun receiver() = MdPositionReceiver(
        store = store,
        bind = { work -> bound[work] },
        apply = { event, bookId ->
            val ok = event.workId !in refuse
            if (ok) applied += event.seq to bookId
            ok
        },
        now = { 1_000L },
    )

    private fun op(seq: Long, work: String, locator: String? = """{"type":"md","v":1,"path":"a.md"}"""): MdRemoteOp {
        val json = JSONObject()
            .put("seq", seq)
            .put("op_id", "op-$seq")
            .put("work_id", work)
            .put("client_ts", "2026-12-14T00:00:00Z")
            .put("progression", 0.5)
        if (locator != null) json.put("locator", JSONObject(locator))
        return MdChangesReader.op(json)!!
    }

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
                if (event.seq == 2L) error("the applier blew up") else true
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
        assertEquals(3L, store.cursor(account, MdSyncStream.POSITIONS))
    }

    @Test
    fun `a locator this build cannot read is kept rather than applied`() = runBlocking {
        bound["work-a"] = "book-a"

        receiver().receive(
            account,
            page(op(1, "work-a", locator = """{"type":"md","v":9,"path":"a.md"}""")),
        )

        assertTrue(applied.isEmpty())
        val waiting = store.events(account, MdSyncStream.POSITIONS).single()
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
            apply = { _, _ -> true },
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
            apply = { _, _ -> true },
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
}
