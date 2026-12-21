package com.chmouel.liseur.data.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdImporter
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.domain.BackedUpBook
import com.chmouel.liseur.domain.BackupContents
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
import org.readium.r2.shared.publication.Locator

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
        seedBook("b1", "c1")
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

    private suspend fun seedBook(bookId: String, chapterId: String) {
        md.books().upsert(
            MdBook(bookId = bookId, title = "A Markdown book", author = "Someone", source = "ZIP", rootPath = "/tmp"),
        )
        md.chapters().insertAll(
            listOf(
                MdChapter(
                    chapterId = chapterId,
                    bookId = bookId,
                    ident = "intro.md",
                    title = "第一章",
                    markdown = "# 第一章",
                    html = "<h1>第一章</h1>",
                    anchor = chapterId,
                ),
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
        assertEquals(0, result.alreadyHere)
        assertEquals(1, result.skipped)
        assertTrue(md.notes().list("b1").isEmpty())
    }

    @Test
    fun `a mark follows both its book and chapter aliases`() = runBlocking {
        seed()
        val contents = repository().exportContents()
        md.notes().delete("n1")
        md.books().delete("b1")
        seedBook("b2", "c2")

        val result = repository().importContents(
            contents,
            aliases = mapOf(MdShelfBridge.urlFor("b1") to MdShelfBridge.urlFor("b2")),
            chapterAliases = mapOf(MdShelfBridge.urlFor("b1") to mapOf("c1" to "c2")),
        )

        assertEquals(1, result.added)
        val note = md.notes().list("b2").single()
        assertEquals("c2", note.chapterId)
        assertEquals("原来的句子", note.selectedText)
    }

    @Test
    fun `a mark for a chapter owned by another book is skipped`() = runBlocking {
        seed()
        val contents = repository().exportContents()
        md.notes().delete("n1")
        md.chapters().deleteBook("b1")
        seedBook("b2", "c1")

        val result = repository().importContents(contents)

        assertEquals(BackupResult.Imported(0, 0, skipped = 1), result)
        assertTrue(md.notes().list("b1").isEmpty())
        assertTrue(md.notes().list("b2").isEmpty())
        assertEquals(0, repository().previewContents(contents).matchedMarks)
    }

    @Test
    fun `an epub mark with only a namesake markdown book stays at its epub url`() = runBlocking {
        seed()
        MdShelfBridge(db.bookDao()).register(requireNotNull(md.books().get("b1")))
        val mdBackup = repository().exportContents().books.single()
        val epubUrl = "file:///old/book.epub"
        val epubMark = mdBackup.annotations.single().copy(id = "epub-id", bookId = epubUrl)
        val contents = BackupContents.Readable(listOf(BackedUpBook(epubUrl, mdBackup.title, mdBackup.author, listOf(epubMark))))

        val result = repository().importContents(contents)

        assertEquals(BackupResult.Imported(1, 0), result)
        assertEquals(epubUrl, db.annotationDao().all().single().bookId)
        assertEquals(0, repository().previewContents(contents).matchedBooks)
    }

    @Test
    fun `preview counts a mark whose archived chapter id is a derived alias of the local chapter`() = runBlocking {
        seed()
        val book = repository().exportContents().books.single()
        val mark = book.annotations.single()
        val locator = requireNotNull(Locator.fromJSON(JSONObject(mark.locatorJson)))
        val derived = MdImporter.chapterId("b1", "intro.md")
        val archived = book.copy(
            annotations = listOf(
                mark.copy(
                    locatorJson = locator.copy(
                        locations = locator.locations.copy(
                            otherLocations = locator.locations.otherLocations + ("mdChapter" to derived),
                        ),
                    ).toJSON().toString(),
                ),
            ),
        )
        val contents = BackupContents.Readable(listOf(archived))

        val preview = repository().previewContents(contents)

        assertEquals(1, preview.matchedMarks)
        assertEquals(1, preview.matchedBooks)
    }
}
