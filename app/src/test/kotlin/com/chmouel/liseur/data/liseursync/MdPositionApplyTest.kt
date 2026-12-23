package com.chmouel.liseur.data.liseursync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdProgress
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.ReadingProgress
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdSyncEvent
import com.chmouel.liseur.data.markdown.MdSyncStore
import com.chmouel.liseur.domain.FinishedOverride
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A position arriving from the other phone.
 *
 * The two failure modes this guards are the ones a reader would notice: being
 * sent back to where they were two chapters ago by a replay, and their own
 * position coming back off the feed and pretending to be news.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdPositionApplyTest {

    private lateinit var md: MdDatabase
    private lateinit var library: LiseurDatabase
    private val bookId = "b1"
    private val chapterOne = "c_1"
    private val chapterTwo = "c_2"

    @Before
    fun open() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
        library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        library.bookDao().upsert(
            Book(
                url = MdShelfBridge.urlFor(bookId),
                title = "A book",
                author = null,
                coverPath = null,
                source = MdShelfBridge.SOURCE,
                addedAt = 1000,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
            ),
        )
        library.readingProgressDao().upsert(
            ReadingProgress(MdShelfBridge.urlFor(bookId), "{}", 0.4, updatedAt = 1_000),
        )
        md.books().upsert(
            MdBook(bookId, "A book", "", "ZIP", rootPath = "/tmp/b1", chapterCount = 2),
        )
        md.chapters().upsertAll(
            listOf(
                MdChapter(chapterOne, bookId, orderSort = 0, ident = "a.md", title = "A",
                    markdown = "", html = "", anchor = "a"),
                MdChapter(chapterTwo, bookId, orderSort = 1, ident = "chapter b.md", title = "B",
                    markdown = "", html = "", anchor = "b"),
            ),
        )
    }

    @After
    fun close() {
        md.close()
        library.close()
    }

    private fun event(
        clientTs: Long = 2_000,
        deviceId: String = "phone-a",
        path: String = "chapter b.md",
        anchor: String? = "b:4:0.25",
        highlight: String = "the words",
        kind: String = MdSyncEvent.KIND_POSITION,
        status: String? = null,
        seq: Long = 11L,
    ): MdSyncEvent {
        val locator = JSONObject()
            .put("type", "md")
            .put("v", 1)
            .put("path", path)
            .put("chapter_fraction", 0.25)
        if (anchor != null) locator.put("anchor", anchor)
        locator.put("selector", "p:nth-child(3)")
        if (highlight.isNotEmpty()) {
            locator.put(
                "quote",
                JSONObject().put("before", "前").put("highlight", highlight).put("after", "後"),
            )
        }
        val payload = JSONObject()
            .put("seq", seq)
            .put("op_id", "op-11")
            .put("work_id", "work-a")
            .put("device_id", deviceId)
            .put("client_ts", SyncOps.formatTime(clientTs))
            .put("progression", 0.6)
            .put("locator", locator)
        if (kind != MdSyncEvent.KIND_POSITION) {
            payload.put("kind", kind)
            status?.let { payload.put("reading_status", it) }
        }
        return MdSyncEvent(
            accountKey = "acct",
            stream = "positions",
            seq = seq,
            workId = "work-a",
            opId = "op-11",
            kind = kind,
            payload = payload.toString(),
            reason = MdSyncEvent.REASON_PENDING,
            receivedAt = 2_100,
        )
    }

    @Test
    fun `a remote position lands on the chapter its path names`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")

        assertEquals(MdApplyOutcome.Done, apply.apply(event(), bookId))

        val stored = md.progress().get(bookId)!!
        assertEquals(chapterTwo, stored.chapterId)
        assertEquals("b:4:0.25", stored.anchor)
        assertEquals("p:nth-child(3)", stored.selector)
        assertEquals("the words", stored.quoteHighlight)
        assertEquals("前", stored.quoteBefore)
        assertEquals("後", stored.quoteAfter)
        // The sender's clock: the next comparison is between two senders.
        assertEquals(2_000L, stored.updatedAt)
    }

    @Test
    fun `a bare fraction resumes only on the verified edition`() = runBlocking {
        val book = requireNotNull(md.books().get(bookId))
        md.books().upsert(book.copy(bundleSha256 = "verified-sha"))
        val apply = MdPositionApply(md, library, deviceKey = null)
        val original = event()
        val payload = JSONObject(original.payload).apply {
            remove("locator")
            put("edition_sha", "other-sha")
            put("progression", 0.6)
        }

        assertEquals(
            MdApplyOutcome.Unplaceable(MdUnplaceableReason.EditionMismatch),
            apply.apply(original.copy(payload = payload.toString()), bookId),
        )
        assertNull(md.progress().get(bookId))

        payload.put("edition_sha", "verified-sha")
        assertEquals(MdApplyOutcome.Done, apply.apply(original.copy(payload = payload.toString()), bookId))
        val position = requireNotNull(md.progress().get(bookId))
        assertEquals(md.chapters().list(bookId)[1].chapterId, position.chapterId)
        assertNull(position.anchor)
        assertEquals(0.2, position.chapterFraction!!, 1e-9)
    }

    @Test
    fun `a position older than the local one does not move the reader back`() = runBlocking {
        md.progress().upsert(
            MdProgress(bookId, chapterOne, "b:9:0.1", updatedAt = 5_000),
        )

        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        assertEquals(
            "the record is finished with either way",
            MdApplyOutcome.Done,
            apply.apply(event(clientTs = 2_000), bookId),
        )

        val stored = md.progress().get(bookId)!!
        assertEquals(chapterOne, stored.chapterId)
        assertEquals(5_000L, stored.updatedAt)
    }

    @Test
    fun `replaying the same event changes nothing`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        apply.apply(event(), bookId)
        val first = md.progress().get(bookId)!!

        apply.apply(event(), bookId)

        assertEquals(first, md.progress().get(bookId))
    }

    @Test
    fun `this device's own op coming back is not news`() = runBlocking {
        // Same revision, same place: writing it back would only move the clock.
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        assertEquals(MdApplyOutcome.Done, apply.apply(event(clientTs = 9_000, deviceId = "phone-b"), bookId))

        assertNull("nothing should have been written", md.progress().get(bookId))
    }

    @Test
    fun `a chapter this book does not have keeps the event`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")

        assertEquals(
            MdApplyOutcome.Unplaceable(MdUnplaceableReason.ChapterMissing),
            apply.apply(event(path = "gone.md"), bookId),
        )

        assertNull(md.progress().get(bookId))
    }

    @Test
    fun `a status act lands on the shelf and not as a place`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")

        assertEquals(
            MdApplyOutcome.Done,
            apply.apply(event(kind = MdSyncEvent.KIND_STATUS, status = "paused"), bookId),
        )

        val stored = library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))!!
        assertEquals(FinishedOverride.PAUSED.ordinal, stored.finishedOverride)
        // The act's own progression is not a move.
        assertEquals(0.4, stored.totalProgression ?: 0.0, 1e-9)
        assertNull("a status act is not a place", md.progress().get(bookId))
    }

    @Test
    fun `a pause missed before a later page turn still lands`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        // The reader turned a page here at 1000, after the other device paused
        // at 900. That page turn is not an explicit choice and must not hide
        // the pause the upgrade backfill just recovered.
        library.readingProgressDao().upsert(
            ReadingProgress(
                MdShelfBridge.urlFor(bookId), "{}", 0.4, updatedAt = 1_000,
                finishedOverride = FinishedOverride.WANT_TO_READ.ordinal,
                statusRevision = 1,
            ),
        )
        library.syncPeerStateDao().settleStatus(MdShelfBridge.urlFor(bookId), "acct", 1)

        assertEquals(
            MdApplyOutcome.Done,
            apply.apply(event(kind = MdSyncEvent.KIND_STATUS, status = "paused", clientTs = 900), bookId),
        )

        assertEquals(
            FinishedOverride.PAUSED.ordinal,
            library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))!!.finishedOverride,
        )
    }

    @Test
    fun `a status act waits while a local choice is still unsent`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        library.readingProgressDao().upsert(
            ReadingProgress(
                MdShelfBridge.urlFor(bookId), "{}", 0.4, updatedAt = 5_000,
                finishedOverride = FinishedOverride.WANT_TO_READ.ordinal,
                statusRevision = 1,
            ),
        )

        assertEquals(
            MdApplyOutcome.DeferredStatus,
            apply.apply(event(kind = MdSyncEvent.KIND_STATUS, status = "paused", clientTs = 2_000), bookId),
        )

        assertEquals(
            FinishedOverride.WANT_TO_READ.ordinal,
            library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))!!.finishedOverride,
        )
        assertNull(md.sync().appliedStatus("acct", "work-a"))
    }

    @Test
    fun `a remote status older than an accepted local act leaves the local choice`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        val url = MdShelfBridge.urlFor(bookId)
        library.readingProgressDao().upsert(
            ReadingProgress(
                url, "{}", 0.4, updatedAt = 5_000,
                finishedOverride = FinishedOverride.WANT_TO_READ.ordinal,
                statusRevision = 1,
            ),
        )
        library.syncPeerStateDao().settleStatus(url, "acct", 1)
        MdSyncStore(md).recordLocalStatusAccepted("acct", "work-a", bookId, seq = 10)

        assertEquals(
            MdApplyOutcome.Done,
            apply.apply(event(kind = MdSyncEvent.KIND_STATUS, status = "paused", clientTs = 2_000, seq = 9), bookId),
        )
        assertEquals(
            FinishedOverride.WANT_TO_READ.ordinal,
            library.readingProgressDao().get(url)!!.finishedOverride,
        )

        assertEquals(
            MdApplyOutcome.Done,
            apply.apply(event(kind = MdSyncEvent.KIND_STATUS, status = "finished", clientTs = 3_000, seq = 11), bookId),
        )
        assertEquals(
            FinishedOverride.FINISHED.ordinal,
            library.readingProgressDao().get(url)!!.finishedOverride,
        )
        assertEquals(11L, md.sync().appliedStatus("acct", "work-a")?.seq)
    }

    @Test
    fun `a landed remote position remembers it came from the account`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")

        assertEquals(MdApplyOutcome.Done, apply.apply(event(), bookId))

        assertEquals(MdProgress.ORIGIN_REMOTE, md.progress().get(bookId)!!.origin)
    }

    @Test
    fun `a status choice this build does not know is kept`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")

        assertEquals(
            MdApplyOutcome.Unplaceable(MdUnplaceableReason.UnknownStatus),
            apply.apply(event(kind = MdSyncEvent.KIND_STATUS, status = "levitating"), bookId),
        )
    }

    @Test
    fun `a payload that is not json is finished with rather than retried for ever`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        val broken = event().copy(payload = "not json")

        assertEquals(MdApplyOutcome.Done, apply.apply(broken, bookId))
        assertNull(md.progress().get(bookId))
    }

    @Test
    fun `a position with no words still carries its block`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")

        assertEquals(MdApplyOutcome.Done, apply.apply(event(highlight = ""), bookId))

        val stored = md.progress().get(bookId)!!
        assertEquals("b:4:0.25", stored.anchor)
        assertNull(stored.quoteHighlight)
    }

    @Test
    fun `a position for a book that is gone is kept, not thrown over`() = runBlocking {
        // The shelf row said this work is here; the Markdown book underneath it
        // is not. Writing would break the foreign key and take the page's whole
        // transaction with it — including the cursor.
        md.books().delete(bookId)

        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        assertEquals(
            "the event is worth keeping",
            MdApplyOutcome.Retry,
            apply.apply(event(), bookId),
        )
    }

    @Test
    fun `a position with no readable time is not landed`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        val payload = JSONObject()
            .put("seq", 12)
            .put("op_id", "op-12")
            .put("work_id", "work-a")
            .put("client_ts", "not a time")
            .put("progression", 0.4)
            .put(
                "locator",
                JSONObject().put("type", "md").put("v", 1).put("path", "a.md"),
            )
        val noTime = event().copy(payload = payload.toString())

        assertEquals(MdApplyOutcome.Done, apply.apply(noTime, bookId))
        // 1970 in the column would make every later position look newer than
        // the reader's place.
        assertNull(md.progress().get(bookId))
    }

    @Test
    fun `a chapter path is found again after the book is re-imported elsewhere`() = runBlocking {
        // The same book, imported on this device with the chapter ids this
        // device minted: the locator names a path, so the ids do not matter.
        md.chapters().deleteBook(bookId)
        md.chapters().upsertAll(
            listOf(
                MdChapter("c_local_a", bookId, orderSort = 0, ident = "a.md", title = "A",
                    markdown = "", html = "", anchor = "a"),
                MdChapter("c_local_b", bookId, orderSort = 1, ident = "chapter b.md", title = "B",
                    markdown = "", html = "", anchor = "b"),
            ),
        )

        MdPositionApply(md, library, deviceKey = "phone-b").apply(event(), bookId)

        assertNotNull(md.progress().get(bookId))
        assertEquals("c_local_b", md.progress().get(bookId)!!.chapterId)
    }

    @Test
    fun `a payload with no client timestamp is finished with`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        val payload = JSONObject()
            .put("seq", 13)
            .put("op_id", "op-13")
            .put("work_id", "work-a")
            .put("progression", 0.4)
            .put("locator", JSONObject().put("type", "md").put("v", 1).put("path", "chapter b.md"))
        val noTimestamp = event().copy(payload = payload.toString())

        assertEquals(MdApplyOutcome.Done, apply.apply(noTimestamp, bookId))
        assertNull(md.progress().get(bookId))
    }

    @Test
    fun `a payload with a non positive client timestamp is finished with`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")

        assertEquals(MdApplyOutcome.Done, apply.apply(event(clientTs = 0), bookId))
        assertNull(md.progress().get(bookId))
    }

    @Test
    fun `a position with the same timestamp as the local one changes nothing`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        assertEquals(MdApplyOutcome.Done, apply.apply(event(clientTs = 2_000), bookId))
        val first = md.progress().get(bookId)!!

        val same = event(clientTs = 2_000, path = "a.md", anchor = "a:1:0.1")
        assertEquals(MdApplyOutcome.Done, apply.apply(same, bookId))

        assertEquals(first, md.progress().get(bookId))
    }

    @Test
    fun `an older unplaceable event handed back after a newer one landed changes nothing`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        // The newer op lands at T2 on Chapter 2.
        assertEquals(MdApplyOutcome.Done, apply.apply(event(clientTs = 3_000, path = "chapter b.md"), bookId))
        val landed = md.progress().get(bookId)!!
        assertEquals(chapterTwo, landed.chapterId)
        assertEquals(3_000L, landed.updatedAt)

        // The older event (a lower seq and an earlier clock) was once
        // unplaceable; now its chapter decodes again, it is still only done
        // with — the local place is newer and stays.
        val older = event(clientTs = 2_000, path = "a.md", anchor = "a:1:0.1")
        assertEquals(MdApplyOutcome.Done, apply.apply(older, bookId))

        val after = md.progress().get(bookId)!!
        assertEquals(3_000L, after.updatedAt)
        assertEquals(chapterTwo, after.chapterId)
    }

    @Test
    fun `an older status act handed back after a newer one landed changes nothing`() = runBlocking {
        val apply = MdPositionApply(md, library, deviceKey = "phone-b")
        assertEquals(
            MdApplyOutcome.Done,
            apply.apply(event(kind = MdSyncEvent.KIND_STATUS, status = "paused", clientTs = 5_000), bookId),
        )
        val landed = library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))!!
        assertEquals(FinishedOverride.PAUSED.ordinal, landed.finishedOverride)

        assertEquals(
            MdApplyOutcome.Done,
            apply.apply(event(kind = MdSyncEvent.KIND_STATUS, status = "finished", clientTs = 6_000, seq = 10), bookId),
        )

        val after = library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))!!
        assertEquals(FinishedOverride.PAUSED.ordinal, after.finishedOverride)
    }
}
