package com.chmouel.liseur.data.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.domain.BackupContents
import com.chmouel.liseur.domain.decodeAnnotationBackup
import java.io.File
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A Markdown ribbon through the archive's `annotations.json`.
 *
 * A ribbon has no id of its own — its key is (book, chapter, anchor) — and it
 * travels as a `BOOKMARK` entry beside the EPUB marks. `MdAnnotationBackupTest`
 * covers the entry it becomes; what neither side covered is the file: written
 * by `writeContents`, read back by `importContents`, and filed in `md_bookmark`
 * rather than in `md_note` or in the EPUB `annotations` table.
 *
 * The second case is the retry: a restore that runs twice must leave one
 * ribbon, not two, because the derived id is what says they are the same mark.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class SettingsBackupMarkdownBookmarkTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var library: LiseurDatabase
    private lateinit var md: MdDatabase
    private lateinit var annotations: AnnotationBackupRepository

    private val bookId = "b0123456789abcdef"
    private val chapterId = "c_0123456789ab"
    private val anchor = "b:2:0.5"

    @Before
    fun open() {
        context = ApplicationProvider.getApplicationContext()
        library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
        annotations = AnnotationBackupRepository(context, library.annotationDao(), library.bookDao())
            .apply { markdown = md }
    }

    @After
    fun close() {
        library.close()
        md.close()
    }

    private suspend fun seed() {
        md.books().upsert(
            MdBook(
                bookId = bookId,
                title = "Ribbon Book",
                author = "Ada Lovelace",
                source = "ZIP",
                rootPath = File(context.filesDir, "md/books/$bookId").apply { mkdirs() }.absolutePath,
                chapterCount = 1,
                sourceFingerprint = "0011223344556677",
            ),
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
        md.bookmarks().upsert(
            MdBookmark(
                bookId = bookId,
                chapterId = chapterId,
                anchor = anchor,
                createdAt = 1_700_000_002_000,
                text = "where I stopped",
                chapter = "第一章",
                selector = "body > p:nth-of-type(7)",
                quoteBefore = "before",
                quoteAfter = "after",
            ),
        )
    }

    private fun JSONObject.singleRibbon(): JSONObject {
        val books = getJSONArray("books")
        assertEquals(1, books.length())
        val book = books.getJSONObject(0)
        assertEquals(MdShelfBridge.urlFor(bookId), book.getString("book_id"))
        val marks = book.getJSONArray("annotations")
        assertEquals(1, marks.length())
        return marks.getJSONObject(0)
    }

    @Test
    fun `a ribbon leaves and comes back as a ribbon, not a note`() = runTest {
        seed()
        val file = folder.newFile("annotations.json")

        assertEquals(1, annotations.writeContents(file, 4L * 1024 * 1024))
        val json = JSONObject(file.readText())
        val entry = json.singleRibbon()
        assertEquals("BOOKMARK", entry.getString("kind"))
        assertEquals("where I stopped", entry.getString("text"))
        assertEquals("第一章", entry.getString("chapter"))

        // The device that restores this file has the book, not the ribbon.
        md.bookmarks().deleteById(md.bookmarks().list(bookId).single().bookmarkId)
        assertTrue(md.bookmarks().list(bookId).isEmpty())

        val contents = decodeAnnotationBackup(file.readText()) as BackupContents.Readable
        val restored = annotations.importContents(contents)
        assertEquals(1, restored.added)
        assertEquals(0, restored.alreadyHere)

        val ribbon = md.bookmarks().list(bookId).single()
        assertEquals(chapterId, ribbon.chapterId)
        assertEquals(anchor, ribbon.anchor)
        assertEquals(1_700_000_002_000, ribbon.createdAt)
        assertEquals("where I stopped", ribbon.text)
        assertEquals("第一章", ribbon.chapter)
        assertEquals("body > p:nth-of-type(7)", ribbon.selector)
        assertEquals("before", ribbon.quoteBefore)
        assertEquals("after", ribbon.quoteAfter)

        // A ribbon is not a note, and it is not an EPUB annotation either.
        assertTrue(md.notes().forChapter(bookId, chapterId).isEmpty())
        assertTrue(library.annotationDao().all().isEmpty())
    }

    @Test
    fun `restoring the same file twice leaves one ribbon`() = runTest {
        seed()
        val file = folder.newFile("annotations.json")
        annotations.writeContents(file, 4L * 1024 * 1024)
        val contents = decodeAnnotationBackup(file.readText()) as BackupContents.Readable

        val again = annotations.importContents(contents)

        assertEquals(0, again.added)
        assertEquals(1, again.alreadyHere)
        assertEquals(1, md.bookmarks().list(bookId).size)
    }
}
