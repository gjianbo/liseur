package com.chmouel.liseur.data.library

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdAsset
import com.chmouel.liseur.data.markdown.MdBackupRepository
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdBundleExporter
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdImporter
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdProgress
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdShelfProjection
import com.chmouel.liseur.data.markdown.MdSource
import com.chmouel.liseur.data.settings.AppSettingsRepository
import com.chmouel.liseur.data.settings.ReaderPreferencesRepository
import com.chmouel.liseur.data.settings.UserFontRepository
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A Markdown book through the settings backup, end to end.
 *
 * The marks already travelled (`MdBackupRoundTripTest`); what this covers is the
 * book they belong to. Without it a restore brings back highlights and places
 * for a book nobody can open, and the reader is told nothing was missing.
 *
 * The bundle in the archive is the reader's own export, so a book that comes
 * back is the book that went in — same id, same chapter ids, same place.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class SettingsBackupMarkdownTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var library: LiseurDatabase
    private lateinit var md: MdDatabase

    private val fingerprint = "0123456789abcdef"
    private val mGithubUrl = "https://github.com/example/engineering/archive/refs/heads/main.zip"
    private val bookId = MdImporter.sha256(mGithubUrl).take(16)
    private val chapterId = MdImporter.chapterId(bookId, "intro.md")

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

    private fun bundleStorage(): File =
        File(context.filesDir, "md/bundles").apply { mkdirs() }

    private fun exporter(): MdBundleExporter =
        MdBundleExporter(bundleStorage(), md.books(), md.chapters(), md.assets())

    private fun importer(): MdImporter = MdImporter(context, library.bookDao(), md)

    private fun markdownBackup(): MdBackupRepository =
        MdBackupRepository(md, exporter(), importer()) { id -> MdShelfProjection.fromStored(md, library, id) }

    private suspend fun repository(scope: kotlinx.coroutines.CoroutineScope): SettingsBackupRepository {
        val app = AppSettingsRepository(store("app.preferences_pb"))
        val reader = ReaderPreferencesRepository(store("reader.preferences_pb"))
        val fonts = UserFontRepository(context, scope, loadCheck = { true })
        return SettingsBackupRepository(
            context,
            app,
            reader,
            fonts,
            // The marks that travel beside the book, in the same archive.
            AnnotationBackupRepository(context, library.annotationDao(), library.bookDao()).apply { markdown = md },
            ReadingPositionBackupRepository(
                library.readingProgressDao(),
                library.bookDao(),
                {},
                inTransaction = { work -> library.withTransaction { work() } },
            ),
            CompanionBackupRepository({ error("no companion here") }, library.bookDao(), storeExists = { false }),
            books = BookBackupRepository(context, library.bookDao()) { _, _ -> ImportResult.Failed },
            markdown = markdownBackup(),
        )
    }

    /** A book on this device: rows, a source tree, and a place in it. */
    private suspend fun seed() {
        val root = File(context.filesDir, "md/books/$bookId").apply { mkdirs() }
        val src = File(root, "src").apply { mkdirs() }
        File(src, "SUMMARY.md").writeText("- [Intro](intro.md)\n")
        File(src, "intro.md").writeText("# Intro\n\nA paragraph.\n")
        File(root, "assets").mkdirs()
        File(root, "assets/ab12cd34ef56.png").writeText("png")

        md.books().upsert(
            MdBook(
                bookId = bookId,
                title = "Harness Engineering",
                author = "Ada Lovelace",
                source = MdSource.GITHUB.name,
                sourceUrl = mGithubUrl,
                rootPath = root.absolutePath,
                chapterCount = 1,
                sourceFingerprint = fingerprint,
            ),
        )
        md.chapters().upsertAll(
            listOf(
                MdChapter(
                    chapterId = chapterId,
                    bookId = bookId,
                    orderSort = 0,
                    ident = "intro.md",
                    title = "Intro",
                    level = 0,
                    markdown = "# Intro\n",
                    html = "<h1>Intro</h1><p>A paragraph.</p>",
                    anchor = chapterId,
                ),
            ),
        )
        md.assets().upsertAll(
            listOf(
                MdAsset(
                    bookId = bookId,
                    relPath = "images/arch.png",
                    filePath = File(root, "assets/ab12cd34ef56.png").absolutePath,
                    type = "image/png",
                ),
            ),
        )
        md.progress().upsert(
            MdProgress(
                bookId = bookId,
                chapterId = chapterId,
                anchor = "b:2:0.6",
                updatedAt = 1_700_000_000_000,
                selector = "body > p:nth-of-type(1)",
                quoteBefore = "A ",
                quoteHighlight = "paragraph",
                chapterFraction = 0.6,
            ),
        )
        md.notes().upsert(
            MdNote(
                noteId = "n1",
                bookId = bookId,
                chapterId = chapterId,
                anchor = "r:5:10",
                kind = "HIGHLIGHT",
                selectedText = "A paragraph",
                chapter = "Intro",
                selector = "body > p:nth-of-type(1)",
            ),
        )
        md.bookmarks().upsert(MdBookmark(bookId, chapterId, "b:3:0.4", text = "Bookmark"))
    }

    @Test
    fun `a markdown book is offered once in the settings backup candidate list`() = runTest {
        seed()
        MdShelfBridge(library.bookDao()).register(md.books().get(bookId)!!)

        val candidates = repository(this).bookCandidates()

        assertEquals(1, candidates.count { it.url == MdShelfBridge.urlFor(bookId) })
    }

    @Test
    fun `a markdown book travels in the archive with its place`() = runTest {
        seed()
        val zip = File(folder.root, "with-markdown.zip")
        val result = repository(this).exportTo(
            Uri.fromFile(zip),
            bookUrls = setOf(MdShelfBridge.urlFor(bookId)),
        )
        assertTrue("export failed: $result", result is SettingsBackupExportResult.Exported)
        assertEquals(1, (result as SettingsBackupExportResult.Exported).mdBooks)

        ZipFile(zip).use { archive ->
            val bookEntries = archive.entries().asSequence().map { it.name }.filter { it.startsWith("books/") }.toList()
            assertEquals(1, bookEntries.size)
            assertTrue("a bundle travels as .mdz", bookEntries.single().endsWith(".mdz"))

            val index = JSONObject(archive.getInputStream(archive.getEntry("books.json")).reader().readText())
            val record = index.getJSONArray("books").getJSONObject(0)
            assertEquals(MdShelfBridge.urlFor(bookId), record.getString("book_id"))
            assertEquals("markdown", record.getString("kind"))
            assertEquals(bookEntries.single(), "books/${record.getString("sha256")}.mdz")

            val places = JSONObject(archive.getInputStream(archive.getEntry("md_positions.json")).reader().readText())
            val place = places.getJSONArray("positions").getJSONObject(0)
            assertEquals(bookId, place.getString("book_id"))
            assertEquals(chapterId, place.getString("chapter_id"))
            assertEquals("b:2:0.6", place.getString("anchor"))
        }
    }

    @Test
    fun `a restored markdown book opens, with its place where it was left`() = runTest {
        seed()
        val zip = File(folder.root, "round-trip.zip")
        val uri = Uri.fromFile(zip)
        val backup = repository(this)
        assertTrue(backup.exportTo(uri, bookUrls = setOf(MdShelfBridge.urlFor(bookId))) is SettingsBackupExportResult.Exported)

        // The book goes away, as it would on a new phone.
        md.books().delete(bookId)
        // Spelled out rather than left to the cascade: a device that never had
        // the book has no rows at all, and the fixture has to look like one.
        md.notes().delete("n1")
        md.bookmarks().list(bookId).forEach { md.bookmarks().deleteById(it.bookmarkId) }
        md.progress().clear(bookId)
        File(context.filesDir, "md/books/$bookId").deleteRecursively()

        val inspection = backup.inspect(uri)
        assertTrue("inspection failed: $inspection", inspection is SettingsBackupInspection.Ready)
        val preview = (inspection as SettingsBackupInspection.Ready).preview
        assertEquals(1, preview.mdBookCount)
        assertEquals(1, preview.mdBooksToImport)
        assertEquals(1, preview.positionCount)

        val restored = backup.restore(inspection.archiveId)
        assertTrue("restore failed: $restored", restored is SettingsBackupRestoreResult.Restored)
        restored as SettingsBackupRestoreResult.Restored
        assertEquals(1, restored.mdBooksImported)
        assertEquals(0, restored.mdBookFailures)
        assertEquals(1, restored.positionsRestored)
        assertEquals(
            "the highlight and bookmark came back with the book: $restored",
            2,
            restored.annotationsAdded,
        )

        val book = md.books().get(bookId)
        assertNotNull("the book did not come back under its own id", book)
        assertEquals("Harness Engineering", book!!.title)
        assertEquals(1, md.chapters().list(bookId).size)

        val place = md.progress().get(bookId)
        assertEquals("b:2:0.6", place?.anchor)
        assertEquals(chapterId, place?.chapterId)
        assertEquals("body > p:nth-of-type(1)", place?.selector)
        assertEquals("A paragraph", md.notes().list(bookId).single().selectedText)
        assertEquals(chapterId, md.bookmarks().list(bookId).single().chapterId)

        // And it is on the shelf, not only in its own database.
        assertNotNull(library.bookDao().getByUrl(MdShelfBridge.urlFor(bookId)))
        assertEquals(0.6, library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))?.totalProgression)
        assertEquals(1_700_000_000_000, library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))?.readAt)
        assertNull(md.books().get(MdImporter.sha256(fingerprint).take(16)))
    }

    @Test
    fun `a newer place on this device is not replaced by the archive`() = runTest {
        seed()
        val zip = File(folder.root, "older-place.zip")
        val uri = Uri.fromFile(zip)
        val backup = repository(this)
        MdShelfBridge(library.bookDao()).register(requireNotNull(md.books().get(bookId)))
        MdShelfProjection.fromStored(md, library, bookId)
        assertTrue(backup.exportTo(uri, bookUrls = setOf(MdShelfBridge.urlFor(bookId))) is SettingsBackupExportResult.Exported)

        // Read on: the place in the archive is now the older one.
        md.progress().upsert(
            MdProgress(
                bookId = bookId, chapterId = chapterId, anchor = "b:4:0.8",
                updatedAt = 1_700_000_900_000, chapterFraction = 0.8,
            ),
        )
        MdShelfProjection.fromStored(md, library, bookId)

        val inspection = backup.inspect(uri) as SettingsBackupInspection.Ready
        val restored = backup.restore(inspection.archiveId)
        assertTrue("restore failed: $restored", restored is SettingsBackupRestoreResult.Restored)
        assertEquals(1, (restored as SettingsBackupRestoreResult.Restored).positionsRestored)
        assertEquals("b:4:0.8", md.progress().get(bookId)?.anchor)
        assertEquals(0.8, library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))?.totalProgression)
    }

    @Test
    fun `markdown marks whose chapter is gone are counted as skipped`() = runTest {
        seed()
        val uri = Uri.fromFile(folder.newFile("missing-chapter.zip"))
        val backup = repository(this)
        assertTrue(backup.exportTo(uri, bookUrls = setOf(MdShelfBridge.urlFor(bookId))) is SettingsBackupExportResult.Exported)

        md.chapters().deleteBook(bookId)

        val inspection = backup.inspect(uri) as SettingsBackupInspection.Ready
        val restored = backup.restore(inspection.archiveId) as SettingsBackupRestoreResult.Restored
        assertEquals(0, restored.annotationsAdded)
        assertEquals(2, restored.annotationsSkipped)
    }

    @Test
    fun `a fingerprint match restores marks and position by path without replacing chapters or files`() = runTest {
        seed()
        val uri = Uri.fromFile(folder.newFile("alias.zip"))
        val backup = repository(this)
        val archivedUrl = MdShelfBridge.urlFor(bookId)
        assertTrue(backup.exportTo(uri, bookUrls = setOf(archivedUrl)) is SettingsBackupExportResult.Exported)

        val original = requireNotNull(md.books().get(bookId))
        val originalChapter = md.chapters().list(bookId).single()
        val localId = "legacy-book-id"
        val localChapterId = "c_old_local_id"
        val localRoot = folder.newFolder("local-book")
        val localFile = File(localRoot, "intro.md").apply { writeText("Keep the local source file") }
        val localBook = original.copy(bookId = localId, title = "Local metadata", rootPath = localRoot.absolutePath)
        val localChapter = originalChapter.copy(bookId = localId, chapterId = localChapterId, html = "<p>Keep me</p>")
        md.books().delete(bookId)
        // The marks belonged to the archived book; this device only has the
        // locally imported copy under another id.
        md.notes().delete("n1")
        md.bookmarks().list(bookId).forEach { md.bookmarks().deleteById(it.bookmarkId) }
        md.books().upsert(localBook)
        md.chapters().insertAll(listOf(localChapter))

        val inspection = backup.inspect(uri) as SettingsBackupInspection.Ready
        val restored = backup.restore(inspection.archiveId) as SettingsBackupRestoreResult.Restored

        assertEquals(0, restored.mdBooksImported)
        assertEquals(1, restored.mdBooksAlreadyPresent)
        assertEquals(1, restored.positionsRestored)
        assertEquals(2, restored.annotationsAdded)
        assertEquals(listOf(localId), md.books().list().map { it.bookId })
        assertEquals(localBook, md.books().get(localId))
        assertEquals(localChapter, md.chapters().list(localId).single())
        assertEquals("Keep the local source file", localFile.readText())
        assertEquals(localChapterId, md.notes().list(localId).single().chapterId)
        assertEquals(localChapterId, md.bookmarks().list(localId).single().chapterId)
        assertEquals(localChapterId, md.progress().get(localId)?.chapterId)
        assertEquals(0.6, library.readingProgressDao().get(MdShelfBridge.urlFor(localId))?.totalProgression)
    }

    private fun store(name: String) = PreferenceDataStoreFactory.create { folder.newFile(name) }
}
