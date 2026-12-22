package com.chmouel.liseur.data.liseursync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdSyncEvent
import com.chmouel.liseur.data.markdown.MdSyncStore
import com.chmouel.liseur.data.markdown.MdSyncStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * What a skipped Markdown position leaves behind: log lines, counts, and the
 * account-scoped stock the settings summary reads.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdUnplaceableReportTest {

    private lateinit var md: MdDatabase
    private lateinit var library: LiseurDatabase
    private lateinit var store: MdSyncStore
    private val bound = mutableMapOf("work-a" to "book-a", "work-c" to "book-a")
    private val account = "acct-1"

    @Before
    fun open() = runBlocking {
        ShadowLog.clear()
        md = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MdDatabase::class.java,
        ).build()
        library = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            LiseurDatabase::class.java,
        ).build()
        store = MdSyncStore(md)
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

    private fun realReceiver(now: () -> Long = { 1_000L }) = MdPositionReceiver(
        store = store,
        bind = { work -> bound[work] },
        apply = MdPositionApply(md, library, deviceKey = "device-self")::apply,
        now = now,
    )

    private fun op(
        seq: Long,
        work: String,
        locator: String? = """{"type":"md","v":1,"path":"a.md"}""",
        clientTs: String = "2026-12-14T00:00:01Z",
        kind: String? = null,
        readingStatus: String? = null,
    ): MdRemoteOp {
        val json = JSONObject()
            .put("seq", seq)
            .put("op_id", "op-$seq")
            .put("work_id", work)
            .put("client_ts", clientTs)
            .put("progression", 0.5)
        if (kind != null) json.put("kind", kind)
        if (readingStatus != null) json.put("reading_status", readingStatus)
        if (locator != null) json.put("locator", JSONObject(locator))
        return MdChangesReader.op(json)!!
    }

    private fun page(vararg ops: MdRemoteOp, highWater: Long = ops.maxOf { it.seq }) =
        MdChangesPage(ops.toList(), highWater, hasMore = false)

    @Test
    fun `each downgrade logs one line with work id, seq, kind and reason`() = runBlocking {
        val receiver = realReceiver()
        receiver.receive(
            account,
            page(
                // Chapter not in this copy.
                op(1, "work-a", locator = """{"type":"md","v":1,"path":"a.md"}"""),
                // A status choice this build does not know.
                op(
                    2,
                    "work-a",
                    locator = """{"type":"md","v":1,"path":"Chapter 1.md"}""",
                    kind = MdSyncEvent.KIND_STATUS,
                    readingStatus = "zzz-unknown",
                ),
                // A position with no locator at all: the codec cannot decode it.
                op(3, "work-a", locator = null),
            ),
        )

        var clock = 1_000L
        val retrying = MdPositionReceiver(
            store = store,
            bind = { work -> bound[work] },
            apply = { _, _ -> MdApplyOutcome.Retry },
            now = { clock },
        )
        retrying.receive(account, page(op(4, "work-c"), highWater = 4))
        clock += MdPositionReceiver.STUCK_DAYS_MS
        retrying.receive(account, MdChangesPage(emptyList(), highWater = 5, hasMore = false))

        val logs = ShadowLog.getLogsForTag("liseur-sync-positions")
            .map { it.msg }
        assertEquals("one line per downgrade, four downgrades: $logs", 4, logs.size)
        val expected = listOf(
            "work_id=work-a seq=1 kind=position reason=chapter_missing",
            "work_id=work-a seq=2 kind=status reason=unknown_status",
            "work_id=work-a seq=3 kind=position reason=locator_unreadable",
            "work_id=work-c seq=4 kind=position reason=stuck_age",
        )
        for (fragment in expected) {
            assertEquals(
                "expected exactly one line carrying [$fragment] in $logs",
                1,
                logs.count { it.contains(fragment) },
            )
        }
    }

    @Test
    fun `the report carries this pass's downgrades and the account's unplaceable stock`() = runBlocking {
        val receiver = realReceiver()
        val first = receiver.receive(
            account,
            page(
                op(1, "work-a", locator = """{"type":"md","v":1,"path":"a.md"}"""),
                op(2, "work-a", locator = """{"type":"md","v":1,"path":"a.md"}"""),
            ),
        )

        assertEquals(0, first.applied)
        assertEquals(2, first.staged)
        assertEquals(2, first.degraded)
        assertEquals(2, first.unplaceable)
        assertEquals(2, md.sync().eventCountWithReason(account, MdSyncEvent.REASON_UNPLACEABLE))
        assertEquals(2, store.eventCount(account, MdSyncEvent.REASON_UNPLACEABLE))

        // A later pass that downgrades nothing still reports the same stock.
        val second = receiver.receive(
            account,
            page(
                op(3, "work-a", locator = """{"type":"md","v":1,"path":"Chapter 1.md"}"""),
                highWater = 3,
            ),
        )
        assertEquals(1, second.applied)
        assertEquals(0, second.degraded)
        assertEquals(2, second.unplaceable)

        val drained = receiver.drain(account)
        assertEquals(0, drained.degraded)
        assertEquals(2, drained.unplaceable)

        // Another account's stock is counted on its own.
        val other = receiver.receive(
            "acct-2",
            page(op(1, "work-a", locator = """{"type":"md","v":1,"path":"a.md"}""")),
        )
        assertEquals(1, other.degraded)
        assertEquals(1, other.unplaceable)
        assertEquals(2, store.eventCount(account, MdSyncEvent.REASON_UNPLACEABLE))
        assertEquals(1, store.eventCount("acct-2", MdSyncEvent.REASON_UNPLACEABLE))
        assertEquals(
            2,
            store.events(account, MdSyncStream.POSITIONS, MdSyncEvent.REASON_UNPLACEABLE).size,
        )
        assertTrue(store.events(account, MdSyncStream.POSITIONS).all { it.reason == MdSyncEvent.REASON_UNPLACEABLE })
    }
}
