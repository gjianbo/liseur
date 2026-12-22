package com.chmouel.liseur.data.markdown

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.LiseurDatabase
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Removing a Markdown book's download keeps its annotations, and downloading
 * the same edition again brings them back on the same chapter ids.
 *
 * A bundle's identity is its source fingerprint, and its chapter ids are
 * derived from `(bookId, path)`, so the same bundle imported again lands on the
 * same book and chapter ids the marks are keyed by. A different fingerprint is
 * a different book and inherits nothing.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdAnnotationRetentionTest {

    private lateinit var context: Context
    private lateinit var library: LiseurDatabase
    private lateinit var md: MdDatabase

    @Before
    fun open() {
        context = ApplicationProvider.getApplicationContext()
        library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
    }

    @After
    fun close() {
        library.close()
        md.close()
    }

    private fun root(name: String): File = File(context.filesDir, "$name-${System.nanoTime()}").apply { mkdirs() }

    private fun bundleInput(root: File, fingerprint: String = "0123456789abcdef"): MdBundleWriter.Input {
        val src = File(root, "src").apply { mkdirs() }
        File(src, "SUMMARY.md").writeText("- [Intro](intro.md)\n  - [Run](deploy/run.md)\n")
        File(src, "intro.md").writeText("# Intro\n\nSee [run](deploy/run.md#deep).\n")
        File(src, "deploy").mkdirs()
        File(src, "deploy/run.md").writeText("# Run\n")
        File(root, "assets").mkdirs()
        File(root, "assets/ab12cd34ef56.png").writeText("png")
        return MdBundleWriter.Input(
            book = MdBook(
                bookId = "3c78a38ed674e174",
                title = "Harness Engineering",
                author = "Ada Lovelace",
                source = MdSource.ZIP.name,
                rootPath = root.absolutePath,
                chapterCount = 2,
                sourceFingerprint = fingerprint,
            ),
            chapters = listOf(
                MdChapter(
                    chapterId = "c_aaaaaaaaaaaa",
                    bookId = "3c78a38ed674e174",
                    orderSort = 0,
                    ident = "intro.md",
                    title = "Intro",
                    level = 0,
                    markdown = "# Intro\n",
                    html = "<h1>Intro</h1><a href=\"md://c_bbbbbbbbbbbb#deep\">run</a>",
                    anchor = "c_aaaaaaaaaaaa",
                ),
                MdChapter(
                    chapterId = "c_bbbbbbbbbbbb",
                    bookId = "3c78a38ed674e174",
                    orderSort = 1,
                    ident = "deploy/run.md",
                    title = "Run",
                    level = 1,
                    markdown = "# Run\n",
                    html = "<h1 id=\"deep\">Run</h1><img src=\"ab12cd34ef56.png\">",
                    anchor = "c_bbbbbbbbbbbb",
                ),
            ),
            assets = listOf(
                MdAsset(
                    bookId = "3c78a38ed674e174",
                    relPath = "images/arch.png",
                    filePath = File(root, "assets/ab12cd34ef56.png").absolutePath,
                    type = "image/png",
                ),
            ),
            sourceRoot = src,
            cover = null,
        )
    }

    @Test
    fun `download removal keeps annotations and the same bundle brings them back on the same chapters`() = runBlocking {
        val root = root("retention")
        val archive = File(root, "book.zip")
        MdBundleWriter.write(bundleInput(root), archive)
        val importer = MdImporter(context, library.bookDao(), md)

        val first = importer.importBundle(archive)
        assertTrue("import failed: $first", first is MdImporter.Result.Ok)
        val import = first as MdImporter.Result.Ok
        val bookId = import.bookId
        val chapters = md.chapters().list(bookId).sortedBy { it.orderSort }
        val intro = chapters.first { it.ident == "intro.md" }
        val run = chapters.first { it.ident == "deploy/run.md" }
        assertEquals("c_" + MdImporter.sha256(bookId + "intro.md").take(12), intro.chapterId)
        assertEquals("c_" + MdImporter.sha256(bookId + "deploy/run.md").take(12), run.chapterId)

        var clock = 1_000L
        val annotations = MdAnnotationRepository(md, deviceKey = { "device-a" }, now = { clock })
        annotations.saveNote(
            bookId, intro.chapterId, intro.title, "the passage", "my thought", "YELLOW", "r:1:2",
            MdAnchorRef(selector = "body > p:nth-of-type(1)", before = "See ", highlight = "the passage", after = "."),
        )
        annotations.toggleBookmark(bookId, run.chapterId, run.title, "the table", "b:3:0.4")
        md.assets().upsertAll(listOf(MdAsset(bookId = bookId, relPath = "images/arch.png", filePath = "/tmp/x.png", type = "image")))
        md.progress().upsert(MdProgress(bookId = bookId, chapterId = intro.chapterId, anchor = "r:1:2", updatedAt = clock))
        md.explainAnswers().save(
            MdExplainAnswer(
                bookId = bookId, chapterId = intro.chapterId, answerKey = "key",
                selection = "the passage", answer = "an answer", updatedAt = clock,
            ),
        )

        val notesBefore = md.notes().list(bookId)
        val bookmarksBefore = md.bookmarks().list(bookId)
        val note = notesBefore.single()
        val bookmark = bookmarksBefore.single()
        assertNotNull(note.wireId)
        assertNotNull(bookmark.wireId)
        assertEquals("intro.md", note.chapterPath)
        assertEquals("deploy/run.md", bookmark.chapterPath)

        // In-flight sync state must survive the download removal too.
        val store = MdAnnotationStore(md)
        store.put(
            MdAnnotationSync(
                accountKey = "acct",
                wireId = note.wireId!!,
                bookId = bookId,
                workId = "work-1",
                rev = 3,
                seq = 12,
                pendingKind = MdAnnotationSync.PENDING_WRITE,
                pendingJson = "{\"id\":\"${note.wireId}\"}",
                pendingFingerprint = "fp",
                updatedAt = clock,
            ),
        )

        importer.forgetBooks(listOf(MdShelfBridge.urlFor(bookId)))

        assertNull(md.books().get(bookId))
        assertTrue(md.chapters().list(bookId).isEmpty())
        assertTrue(md.assets().list(bookId).isEmpty())
        assertNull(md.progress().get(bookId))
        assertNull(md.explainAnswers().answer(bookId, intro.chapterId, "key"))
        assertEquals(notesBefore, md.notes().list(bookId))
        assertEquals(bookmarksBefore, md.bookmarks().list(bookId))
        assertEquals(notesBefore, annotations.notes(bookId).let { flow -> flow.first() })
        assertEquals(bookmarksBefore, annotations.bookmarks(bookId).let { flow -> flow.first() })
        assertNotNull("sync state survives while the download is gone", store.row("acct", note.wireId!!))

        // Same bundle (same fingerprint) downloaded again: same book id, same
        // chapter ids, the same rows the reader lists and draws.
        val second = importer.importBundle(archive)
        assertTrue("second import failed: $second", second is MdImporter.Result.Ok)
        assertEquals(bookId, (second as MdImporter.Result.Ok).bookId)
        val chaptersAgain = md.chapters().list(bookId).sortedBy { it.orderSort }
        assertEquals(chapters.map { it.chapterId to it.ident }, chaptersAgain.map { it.chapterId to it.ident })

        assertEquals(notesBefore, md.notes().list(bookId))
        assertEquals(bookmarksBefore, md.bookmarks().list(bookId))
        assertEquals(notesBefore, md.notes().forChapter(bookId, intro.chapterId))
        assertEquals(bookmarksBefore, md.bookmarks().atAnchor(bookId, run.chapterId, "b:3:0.4"))
        assertEquals(intro.chapterId, md.chapters().byIdent(bookId, note.chapterPath!!)?.chapterId)
        assertEquals(run.chapterId, md.chapters().byIdent(bookId, bookmark.chapterPath!!)?.chapterId)
        assertEquals("my thought", md.notes().list(bookId).single().note)
        assertEquals("the table", md.bookmarks().list(bookId).single().text)

        // A bundle with a different fingerprint is another book: it inherits none.
        val otherRoot = root("other")
        val otherArchive = File(otherRoot, "other.zip")
        MdBundleWriter.write(bundleInput(otherRoot, fingerprint = "fedcba9876543210"), otherArchive)
        val third = importer.importBundle(otherArchive)
        assertTrue("third import failed: $third", third is MdImporter.Result.Ok)
        val otherBookId = (third as MdImporter.Result.Ok).bookId
        assertNotEquals(bookId, otherBookId)
        assertTrue(md.notes().list(otherBookId).isEmpty())
        assertTrue(md.bookmarks().list(otherBookId).isEmpty())
        assertEquals(notesBefore, md.notes().list(bookId))
        assertEquals(bookmarksBefore, md.bookmarks().list(bookId))
    }
}
