package com.chmouel.liseur.data.markdown

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.ReadingProgress
import com.chmouel.liseur.data.library.ReadingSessionRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
 * A position that arrives after its book is gone.
 *
 * `md_progress` has a foreign key back to `md_book`, so writing one for a
 * deleted book throws. The loop that saves them has no handler, and the scope
 * it runs in has none either, which made that a process kill rather than a
 * lost position. The scope here is the test's own, so an exception surfaces as
 * a failed test instead of a crash.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdReadingStateTest {

    private lateinit var context: Context
    private lateinit var db: LiseurDatabase
    private lateinit var md: MdDatabase

    @Before
    fun open() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
    }

    @After
    fun close() {
        db.close()
        md.close()
    }

    private suspend fun seed() {
        md.books().upsert(
            MdBook(bookId = "b1", title = "A book", author = "", source = "ZIP", rootPath = "/tmp/b1"),
        )
        db.bookDao().upsert(
            Book(
                url = MdShelfBridge.urlFor("b1"),
                title = "A book",
                author = null,
                coverPath = null,
                source = MdShelfBridge.SOURCE,
                addedAt = 1000,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
            ),
        )
    }

    @Test
    fun `a position for a deleted book is dropped instead of thrown`() = runBlocking {
        seed()
        val scope = CoroutineScope(coroutineContext)
        val state = MdReadingState(
            "b1", md, db,
            ReadingSessionRecorder(db.readingSessionDao(), MdShelfBridge.urlFor("b1"), scope),
            scope,
        )

        state.record("c1", "r:1:2", 0.5, 0.3, MdAnchorRef(selector = "body > p", highlight = "passage"))
        delay(200)
        assertNotNull(md.progress().get("b1"))
        org.junit.Assert.assertEquals(0.3, md.progress().get("b1")!!.chapterFraction!!, 1e-9)

        // The reader deletes the book, and a checkpoint is already in flight.
        md.books().delete("b1")
        state.record("c1", "r:3:4", 0.6, 0.4)
        delay(200)

        state.close()
        // Nothing was written for it, and nothing was thrown getting here.
        assertNull(md.progress().get("b1"))
    }

    @Test
    fun `a report at the stored remote place leaves the row and shelf untouched`() = runBlocking {
        seed()
        val remote = MdProgress(
            bookId = "b1",
            chapterId = "c1",
            anchor = "b:1:0.5",
            updatedAt = 2_000,
            selector = "p:nth-child(2)",
            quoteHighlight = "remote words",
            origin = MdProgress.ORIGIN_REMOTE,
            chapterFraction = 0.25,
        )
        md.progress().upsert(remote)
        db.readingProgressDao().upsert(
            ReadingProgress(MdShelfBridge.urlFor("b1"), "{}", 0.3, updatedAt = 1_000),
        )
        val scope = CoroutineScope(coroutineContext)
        val state = MdReadingState(
            "b1", md, db,
            ReadingSessionRecorder(db.readingSessionDao(), MdShelfBridge.urlFor("b1"), scope),
            scope,
        )

        state.record("c1", "b:1:0.5", 0.5, 0.25, MdAnchorRef(selector = "p:nth-child(2)", highlight = "local words"))
        delay(200)

        assertEquals(remote, md.progress().get("b1"))
        assertEquals(1_000L, db.readingProgressDao().get(MdShelfBridge.urlFor("b1"))!!.updatedAt)
        state.close()
    }

    @Test
    fun `a local page turn after a remote restore is still stored as local`() = runBlocking {
        seed()
        val remote = MdProgress(
            bookId = "b1",
            chapterId = "c1",
            anchor = "b:1:0.5",
            updatedAt = 2_000,
            origin = MdProgress.ORIGIN_REMOTE,
            chapterFraction = 0.25,
        )
        md.progress().upsert(remote)
        val scope = CoroutineScope(coroutineContext)
        val state = MdReadingState(
            "b1", md, db,
            ReadingSessionRecorder(db.readingSessionDao(), MdShelfBridge.urlFor("b1"), scope),
            scope,
        )

        state.record("c1", "b:1:0.5", 0.4, 0.25)
        state.record("c1", "b:2:0.1", 0.6, 0.5, MdAnchorRef(selector = "p:nth-child(3)", highlight = "turned"))
        delay(200)

        val stored = md.progress().get("b1")!!
        assertEquals("c1", stored.chapterId)
        assertEquals("b:2:0.1", stored.anchor)
        assertEquals(MdProgress.ORIGIN_PAGE_TURN, stored.origin)
        assertTrue(stored.updatedAt >= 2_000)
        assertEquals(0.6, db.readingProgressDao().get(MdShelfBridge.urlFor("b1"))!!.totalProgression!!, 1e-9)
        state.close()
    }

    @Test
    fun `B opened before backfill keeps the default report out and stores the restored turn`() = runBlocking {
        seed()
        val scope = CoroutineScope(coroutineContext)
        val state = MdReadingState(
            "b1", md, db,
            ReadingSessionRecorder(db.readingSessionDao(), MdShelfBridge.urlFor("b1"), scope),
            scope,
        )
        val guard = MdPositionGuard()

        // B opens immediately on a fresh install, before the sync has landed.
        guard.opened(null)
        assertEquals(MdPositionGuard.Report.SETTLED_DEFAULT, guard.onReport("c1", "b:0:0.000000"))
        assertNull("the default report must not create a local place", md.progress().get("b1"))

        // The backfill lands while the page is open, and the page is moved there.
        val remote = MdProgress(
            bookId = "b1",
            chapterId = "c1",
            anchor = "b:4:0.25",
            updatedAt = 2_000,
            origin = MdProgress.ORIGIN_REMOTE,
            chapterFraction = 0.4,
        )
        md.progress().upsert(remote)
        assertTrue(guard.onStored(md.progress().get("b1")!!, alreadyHere = false))
        assertEquals(MdPositionGuard.Report.SETTLED_RESTORED, guard.onReport("c1", "b:4:0.25"))
        delay(200)
        assertEquals("the remote place survives the restore report", remote, md.progress().get("b1"))

        // The reader turns a page after the restore.
        assertEquals(MdPositionGuard.Report.RECORD, guard.onReport("c1", "b:5:0.1"))
        state.record("c1", "b:5:0.1", 0.7, 0.7)
        delay(200)
        val stored = md.progress().get("b1")!!
        assertEquals("b:5:0.1", stored.anchor)
        assertEquals(MdProgress.ORIGIN_PAGE_TURN, stored.origin)
        state.close()
    }

    @Test
    fun `B opened after sync keeps the remote place and turns only when the reader moves`() = runBlocking {
        seed()
        val remote = MdProgress(
            bookId = "b1",
            chapterId = "c2",
            anchor = "b:4:0.25",
            updatedAt = 2_000,
            selector = "p:nth-child(3)",
            quoteHighlight = "remote words",
            origin = MdProgress.ORIGIN_REMOTE,
            chapterFraction = 0.4,
        )
        md.books().upsert(
            MdBook(
                bookId = "b1", title = "A book", author = "", source = "ZIP",
                rootPath = "/tmp/b1", chapterCount = 2,
            ),
        )
        md.chapters().upsertAll(
            listOf(
                MdChapter("c1", "b1", orderSort = 0, ident = "a.md", title = "A", markdown = "", html = "", anchor = "a"),
                MdChapter("c2", "b1", orderSort = 1, ident = "b.md", title = "B", markdown = "", html = "", anchor = "b"),
            ),
        )
        md.progress().upsert(remote)
        val scope = CoroutineScope(coroutineContext)
        val state = MdReadingState(
            "b1", md, db,
            ReadingSessionRecorder(db.readingSessionDao(), MdShelfBridge.urlFor("b1"), scope),
            scope,
        )
        val guard = MdPositionGuard()
        guard.opened(remote)

        assertEquals(MdPositionGuard.Report.SETTLED_RESTORED, guard.onReport("c2", "b:4:0.25"))
        delay(200)
        assertEquals(remote, md.progress().get("b1"))

        assertEquals(MdPositionGuard.Report.SAME_PLACE, guard.onReport("c2", "b:4:0.25"))
        delay(200)
        assertEquals(remote, md.progress().get("b1"))

        assertEquals(MdPositionGuard.Report.RECORD, guard.onReport("c2", "b:5:0.5"))
        state.record("c2", "b:5:0.5", 0.75, 0.6)
        delay(200)
        val stored = md.progress().get("b1")!!
        assertEquals("c2", stored.chapterId)
        assertEquals("b:5:0.5", stored.anchor)
        assertEquals(MdProgress.ORIGIN_PAGE_TURN, stored.origin)
        state.close()
    }
}
