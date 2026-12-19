package com.chmouel.liseur.data.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdShelfBridge
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A Markdown mark through the backup file, end to end.
 *
 * `MdAnnotationBackupTest` covers one mark; this covers the file. The two things
 * that can go wrong here and nowhere else: a Markdown book's marks never
 * reaching the file (they live in a database the backup never opens), and a
 * restore putting them into `annotations` where the Markdown reader cannot see
 * them.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdBackupRoundTripTest {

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

    private fun repository() =
        AnnotationBackupRepository(context, db.annotationDao(), db.bookDao()).apply { markdown = md }

    private suspend fun seed() {
        md.books().upsert(
            MdBook(bookId = "b1", title = "A Markdown book", author = "Someone", source = "ZIP", rootPath = "/tmp/b1"),
        )
        md.notes().upsert(
            MdNote(
                noteId = "n1",
                bookId = "b1",
                chapterId = "c1",
                anchor = "r:135:136",
                kind = "HIGHLIGHT",
                selectedText = "原来的句子",
                chapter = "第一章",
                selector = "body > p:nth-of-type(3)",
                quoteBefore = "before",
                quoteAfter = "after",
            ),
        )
    }

    @Test
    fun `a markdown book's marks are in the backup file`() = runBlocking {
        seed()

        val contents = repository().exportContents()

        val book = contents.books.singleOrNull { MdShelfBridge.isMarkdownUrl(it.bookId) }
        assertEquals(MdShelfBridge.urlFor("b1"), book?.bookId)
        assertEquals(1, book?.annotations?.size)
        assertEquals("原来的句子", book?.annotations?.single()?.text)
    }

    @Test
    fun `a restored mark goes back to md_note, not to annotations`() = runBlocking {
        seed()
        val contents = repository().exportContents()
        md.notes().delete("n1")

        val result = repository().importContents(contents)

        assertEquals(1, result.added)
        assertEquals("原来的句子", md.notes().list("b1").single().selectedText)
        // The upstream table must stay empty: a Markdown mark filed there is
        // invisible to the reader that made it.
        assertEquals(0, db.annotationDao().all().size)
    }

    @Test
    fun `restoring the same file twice adds nothing the second time`() = runBlocking {
        seed()
        val contents = repository().exportContents()

        repository().importContents(contents)
        val again = repository().importContents(contents)

        assertEquals(0, again.added)
        assertEquals(1, again.alreadyHere)
        assertEquals(1, md.notes().list("b1").size)
    }

    @Test
    fun `a mark for a book nobody imported is skipped, not left orphaned`() = runBlocking {
        seed()
        val contents = repository().exportContents()
        // The book goes away but its marks are still in the file.
        md.notes().delete("n1")
        md.books().delete("b1")

        val result = repository().importContents(contents)

        assertEquals(0, result.added)
        assertTrue(md.notes().list("b1").isEmpty())
    }

    @Test
    fun `a mark follows its book through the restore's alias map`() = runBlocking {
        seed()
        val contents = repository().exportContents()
        md.notes().delete("n1")
        md.books().delete("b1")
        md.books().upsert(
            MdBook(bookId = "b2", title = "A Markdown book", author = "Someone", source = "ZIP", rootPath = "/tmp/b2"),
        )

        val result = repository().importContents(
            contents,
            aliases = mapOf(MdShelfBridge.urlFor("b1") to MdShelfBridge.urlFor("b2")),
        )

        assertEquals(1, result.added)
        assertEquals("原来的句子", md.notes().list("b2").single().selectedText)
    }
}
