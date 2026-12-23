package com.chmouel.liseur.data.markdown

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.domain.FinishedOverride
import com.chmouel.liseur.domain.ReadingStatusChoice
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The one place a Markdown position becomes a shelf row.
 *
 * Two callers share it — the reader saving a checkpoint, and a position that
 * arrived from another phone — and the reason it is one function is that they
 * must agree. The check that they cannot drift is also the check that a remote
 * position read backwards does not lower a book's furthest progress.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdShelfProjectionTest {

    private lateinit var context: Context
    private lateinit var db: LiseurDatabase
    private lateinit var md: MdDatabase
    private val url = MdShelfBridge.urlFor("b1")

    @Before
    fun open(): Unit = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
        md.books().upsert(
            MdBook(bookId = "b1", title = "A book", author = "", source = "ZIP", rootPath = "/tmp/b1"),
        )
        md.chapters().upsertAll(
            (0 until 4).map { index ->
                MdChapter("c_$index", "b1", orderSort = index, ident = "ch$index.md",
                    title = "Ch $index", markdown = "", html = "", anchor = "a$index")
            },
        )
        db.bookDao().upsert(
            Book(
                url = url,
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

    @After
    fun close() {
        db.close()
        md.close()
    }

    @Test
    fun `a position is written on the shelf row`() = runBlocking {
        MdShelfProjection.project(db, "b1", 0.42, at = 5_000)

        val stored = db.readingProgressDao().get(url)!!
        assertEquals(0.42, stored.totalProgression ?: 0.0, 1e-9)
        assertEquals(0.42, stored.peakProgression ?: 0.0, 1e-9)
        assertEquals(5_000L, stored.readAt)
    }

    @Test
    fun `a remote position behind the local one does not lower the furthest`() = runBlocking {
        MdShelfProjection.project(db, "b1", 0.8, at = 5_000)

        // The reader turned back, on the other phone.
        MdShelfProjection.project(db, "b1", 0.3, at = 6_000)

        val stored = db.readingProgressDao().get(url)!!
        assertEquals(0.3, stored.totalProgression ?: 0.0, 1e-9)
        assertEquals("the furthest a book was read is not a position", 0.8, stored.peakProgression ?: 0.0, 1e-9)
    }

    @Test
    fun `a book with no shelf row is left alone`() = runBlocking {
        // Deleted while a position was in flight: nothing to project onto, and
        // nothing to throw either.
        MdShelfProjection.project(db, "gone", 0.5, at = 5_000)

        assertEquals(null, db.readingProgressDao().get(MdShelfBridge.urlFor("gone")))
    }

    @Test
    fun `whatever is stored projects to the same fraction the reader uses`() = runBlocking {
        md.progress().upsert(
            MdProgress("b1", "c_2", "b:3:0.2", updatedAt = 7_000, chapterFraction = 0.5),
        )

        MdShelfProjection.fromStored(md, db, "b1")

        val stored = db.readingProgressDao().get(url)
        assertNotNull(stored)
        // (chapter index 2 + 0.5) / 4 chapters
        assertEquals(0.625, stored!!.totalProgression ?: 0.0, 1e-9)
        assertEquals(7_000L, stored.readAt)
    }

    @Test
    fun `a status act pauses the book without moving it`() = runBlocking {
        MdShelfProjection.project(db, "b1", 0.4, at = 5_000)

        MdShelfProjection.applyStatus(db, "b1", ReadingStatusChoice.PAUSED, at = 6_000)

        val stored = db.readingProgressDao().get(url)!!
        // Paused, and still where it was: the act carried the sender's place
        // only so the payload would be complete.
        assertEquals(FinishedOverride.PAUSED.ordinal, stored.finishedOverride)
        assertEquals(0.4, stored.totalProgression ?: 0.0, 1e-9)
        assertEquals(6_000L, stored.updatedAt)
    }

    @Test
    fun `withdrawing a choice hands the book back to its position`() = runBlocking {
        MdShelfProjection.project(db, "b1", 0.4, at = 5_000)
        MdShelfProjection.applyStatus(db, "b1", ReadingStatusChoice.DID_NOT_FINISH, at = 6_000)

        MdShelfProjection.applyStatus(db, "b1", ReadingStatusChoice.AUTOMATIC, at = 7_000)

        val stored = db.readingProgressDao().get(url)!!
        assertEquals(FinishedOverride.NONE.ordinal, stored.finishedOverride)
    }

    @Test
    fun `marking a book read sets the finished stamp`() = runBlocking {
        MdShelfProjection.project(db, "b1", 0.4, at = 5_000)

        MdShelfProjection.applyStatus(db, "b1", ReadingStatusChoice.FINISHED, at = 6_000)

        assertEquals(FinishedOverride.FINISHED.ordinal, db.readingProgressDao().get(url)!!.finishedOverride)
        assertEquals(6_000L, db.bookDao().getByUrl(url)!!.finishedAt)

        MdShelfProjection.applyStatus(db, "b1", ReadingStatusChoice.PAUSED, at = 7_000)
        assertEquals(null, db.bookDao().getByUrl(url)!!.finishedAt)
    }

    @Test
    fun `a book with no stored position projects nothing`() = runBlocking {
        MdShelfProjection.fromStored(md, db, "b1")

        assertEquals(null, db.readingProgressDao().get(url))
    }
}
