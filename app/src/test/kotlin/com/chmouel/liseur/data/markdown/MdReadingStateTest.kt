package com.chmouel.liseur.data.markdown

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.library.ReadingSessionRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
