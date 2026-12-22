package com.chmouel.liseur.data.markdown

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What "remove this book" leaves behind.
 *
 * A Markdown book is three things in three places: rows in `mdbooks.db`, a
 * directory under the app's storage, and a stub row on the shelf. The first and
 * the last are what a reader sees; the directory is what takes up space. All
 * three have to go, and the tests say so one at a time.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdForgetBooksTest {

    private lateinit var context: Context
    private lateinit var db: LiseurDatabase
    private lateinit var md: MdDatabase
    private lateinit var importer: MdImporter

    @Before
    fun open() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
        importer = MdImporter(context, db.bookDao(), md)
    }

    @After
    fun close() {
        db.close()
        md.close()
    }

    /** A book whose files really are on disk, under the storage the importer guards. */
    private fun seed(id: String = "b1"): File = runBlocking {
        val dir = File(context.filesDir, "md/books/$id").apply { mkdirs() }
        File(dir, "01.md").writeText("# One\n")
        md.books().upsert(
            MdBook(
                bookId = id,
                title = "A Markdown book",
                author = "",
                source = "ZIP",
                rootPath = dir.absolutePath,
            ),
        )
        db.bookDao().upsert(
            Book(
                url = MdShelfBridge.urlFor(id),
                title = "A Markdown book",
                author = null,
                coverPath = null,
                source = MdShelfBridge.SOURCE,
                addedAt = 1000,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
            ),
        )
        dir
    }

    @Test
    fun `the rows, the directory and the shelf row all go`() = runBlocking {
        val dir = seed()
        assertTrue(dir.isDirectory)

        importer.forgetBooks(listOf(MdShelfBridge.urlFor("b1")))

        assertNull(md.books().get("b1"))
        assertFalse(dir.exists())
        assertNull(db.bookDao().getByUrl(MdShelfBridge.urlFor("b1")))
    }

    @Test
    fun `a book's marks stay when its download is removed`() = runBlocking {
        seed()
        md.chapters().insertAll(
            listOf(
                MdChapter(
                    chapterId = "c1", bookId = "b1", orderSort = 0, ident = "01.md",
                    title = "One", level = 0, markdown = "# One\n", html = "<h1>One</h1>", anchor = "c1",
                ),
            ),
        )
        md.assets().upsertAll(
            listOf(MdAsset(bookId = "b1", relPath = "a.png", filePath = "/tmp/a.png", type = "image")),
        )
        md.progress().upsert(MdProgress(bookId = "b1", chapterId = "c1", anchor = "r:1:2", updatedAt = 1))
        md.notes().upsert(
            MdNote(
                noteId = "n1", bookId = "b1", chapterId = "c1", anchor = "r:1:2",
                kind = "HIGHLIGHT", selectedText = "passage",
            ),
        )
        md.bookmarks().upsert(
            MdBookmark(bookId = "b1", chapterId = "c1", anchor = "r:3:4", text = "a ribbon"),
        )

        importer.forgetBooks(listOf(MdShelfBridge.urlFor("b1")))

        // Removing the download takes the book, its chapters, assets and place;
        // the reader's marks stay for a re-download of the same edition.
        assertNull(md.books().get("b1"))
        assertTrue(md.chapters().list("b1").isEmpty())
        assertTrue(md.assets().list("b1").isEmpty())
        assertNull(md.progress().get("b1"))
        assertEquals(listOf("n1"), md.notes().list("b1").map { it.noteId })
        assertEquals("passage", md.notes().list("b1").single().selectedText)
        assertEquals("a ribbon", md.bookmarks().list("b1").single().text)
    }

    @Test
    fun `a book that is not markdown is left alone`() = runBlocking {
        seed()

        importer.forgetBooks(listOf("file:///some.epub", "https://example.com/book"))

        assertNotNull(md.books().get("b1"))
        assertNotNull(db.bookDao().getByUrl(MdShelfBridge.urlFor("b1")))
    }

    @Test
    fun `a book's saved explanations go with it`() = runBlocking {
        seed()
        md.explainAnswers().save(
            MdExplainAnswer(
                bookId = "b1",
                chapterId = "c1",
                answerKey = "a key",
                selection = "the passage",
                answer = "what it means",
                updatedAt = 1000,
            ),
        )

        importer.forgetBooks(listOf(MdShelfBridge.urlFor("b1")))

        // Answers are derived from the book like its marks are: a removed book
        // must not leave answers about its text behind.
        assertNull(md.explainAnswers().answer("b1", "c1", "a key"))
    }

    @Test
    fun `a directory outside our storage is not removed`() = runBlocking {
        // rootPath is data, and data can be wrong: a row edited to point at the
        // reader's own documents must not take them with it.
        val outside = File(context.cacheDir, "not-ours").apply { mkdirs() }
        File(outside, "keep.txt").writeText("do not delete")
        md.books().upsert(
            MdBook(bookId = "b2", title = "Edited", author = "", source = "ZIP", rootPath = outside.absolutePath),
        )

        importer.forgetBooks(listOf(MdShelfBridge.urlFor("b2")))

        assertNull(md.books().get("b2"))
        assertTrue(File(outside, "keep.txt").exists())
    }
}
