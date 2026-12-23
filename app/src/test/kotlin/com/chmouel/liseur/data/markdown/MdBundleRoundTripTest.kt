package com.chmouel.liseur.data.markdown

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.LiseurDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A book exported from one device and imported by another, end to end.
 *
 * What this protects is the whole point of the bundle: the second device opens
 * the HTML the first one rendered (not a re-render of its own), its links point
 * at its own chapter ids, and the identity comes from the source fingerprint so
 * that a device which already has the book adopts it instead of adding a copy.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdBundleRoundTripTest {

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

    /** The exporting device: a book, two chapters and one picture. */
    private fun seedSource(root: File): File {
        val src = File(root, "src").apply { mkdirs() }
        File(src, "SUMMARY.md").writeText("- [Intro](intro.md)\n  - [Run](deploy/run.md)\n")
        File(src, "intro.md").writeText("# Intro\n\nSee [run](deploy/run.md#deep).\n")
        File(src, "deploy").mkdirs()
        File(src, "deploy/run.md").writeText("# Run\n")
        File(root, "assets").mkdirs()
        File(root, "assets/ab12cd34ef56.png").writeText("png")
        return src
    }

    private fun seeds(): MdBundleWriter.Input {
        val root = File(context.filesDir, "seed-${System.nanoTime()}").apply { mkdirs() }
        val source = seedSource(root)
        return MdBundleWriter.Input(
            book = MdBook(
                bookId = "3c78a38ed674e174",
                title = "Harness Engineering",
                author = "Ada Lovelace",
                source = MdSource.ZIP.name,
                rootPath = root.absolutePath,
                chapterCount = 2,
                sourceFingerprint = "0123456789abcdef",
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
            sourceRoot = source,
            cover = null,
        )
    }

    private fun importer(database: MdDatabase, books: LiseurDatabase): MdImporter =
        MdImporter(context, books.bookDao(), database)

    @Test
    fun `a downloaded bundle opens with its own chapter ids and its exported html`() = runBlocking {
        val root = File(context.filesDir, "bundle-${System.nanoTime()}").apply { mkdirs() }
        val archive = File(root, "book.zip")
        MdBundleWriter.write(seeds(), archive)

        val result = importer(md, library).importBundle(archive)
        assertTrue("import failed: $result", result is MdImporter.Result.Ok)
        val import = result as MdImporter.Result.Ok
        assertEquals(2, import.chapters)

        val book = md.books().get(import.bookId) ?: error("the book is not in the database")
        assertEquals("Harness Engineering", book.title)
        assertEquals(MdSource.SERVER.name, book.source)
        assertEquals("0123456789abcdef", book.sourceFingerprint)

        val chapters = md.chapters().list(import.bookId).sortedBy { it.orderSort }
        assertEquals(listOf("intro.md", "deploy/run.md"), chapters.map { it.ident })
        // The ids are this device's, derived from the adopted book id exactly
        // as an import would derive them — which is why a mark made before the
        // download still finds its chapter afterwards.
        assertEquals(
            "c_" + MdImporter.sha256(import.bookId + "intro.md").take(12),
            chapters[0].chapterId,
        )

        // The HTML is the one that was exported, with the link pointed at this
        // device's chapter id rather than at the source path.
        assertTrue(
            "the link still names a source path: ${chapters[0].html}",
            chapters[0].html.contains("md://${chapters[1].chapterId}#deep"),
        )
        assertTrue(chapters[0].html.contains("<h1>Intro</h1>"))

        // The picture kept the name the HTML already used.
        val assets = md.assets().list(import.bookId)
        assertEquals(1, assets.size)
        assertEquals("ab12cd34ef56.png", assets[0].relPath)
        assertTrue(File(assets[0].filePath).isFile)
        assertTrue(File(book.rootPath, "assets/ab12cd34ef56.png").isFile)
        assertTrue(File(book.rootPath, "src/deploy/run.md").isFile)
        // The archive's own scaffolding is gone; what is left is a book tree.
        assertTrue(!File(book.rootPath, MdBundle.MANIFEST).exists())
        assertTrue(!File(book.rootPath, MdBundle.HTML_DIR).exists())
    }

    @Test
    fun `a second import of the same archive adopts the first`() = runBlocking {
        val root = File(context.filesDir, "bundle-${System.nanoTime()}").apply { mkdirs() }
        val archive = File(root, "book.zip")
        MdBundleWriter.write(seeds(), archive)

        val first = importer(md, library).importBundle(archive) as MdImporter.Result.Ok
        val second = importer(md, library).importBundle(archive) as MdImporter.Result.Ok

        assertEquals("a re-import added a second copy", first.bookId, second.bookId)
        assertEquals(1, md.books().list().size)
        // Chapter ids survived, so a note or a position taken after the first
        // import still points at the chapter it was made in.
        assertEquals(
            md.chapters().list(first.bookId).map { it.chapterId }.sorted(),
            md.chapters().list(second.bookId).map { it.chapterId }.sorted(),
        )
    }

    @Test
    fun `rerendering the same source imports a separate publication`() = runBlocking {
        val original = seeds()
        val firstZip = File(context.cacheDir, "first-edition.zip")
        val secondZip = File(context.cacheDir, "second-edition.zip")
        MdBundleWriter.write(original, firstZip)
        MdBundleWriter.write(
            original.copy(chapters = original.chapters.map { it.copy(html = it.html + "<p>New render</p>") }),
            secondZip,
        )
        md.books().insert(original.book)
        val importer = importer(md, library)
        val first = importer.importBundle(firstZip) as MdImporter.Result.Ok
        assertEquals("the first bundle adopts an unbound local source", original.book.bookId, first.bookId)
        val oldBook = requireNotNull(md.books().get(first.bookId))
        val oldChapter = md.chapters().list(first.bookId).first()
        md.progress().upsert(MdProgress(first.bookId, oldChapter.chapterId, "h:intro", chapterFraction = 0.3))

        val second = importer.importBundle(secondZip) as MdImporter.Result.Ok
        assertTrue(first.bundleSha256 != second.bundleSha256)
        assertTrue(first.bookId != second.bookId)
        assertEquals(oldBook.sourceFingerprint, md.books().get(second.bookId)?.sourceFingerprint)
        assertEquals(oldBook, md.books().get(first.bookId))
        assertEquals(oldChapter.html, md.chapters().list(first.bookId).first().html)
        assertTrue(File(oldBook.rootPath).isDirectory)
        assertEquals(oldChapter.chapterId, md.progress().get(first.bookId)?.chapterId)
        assertEquals(null, md.progress().get(second.bookId))
        assertEquals(first.bookId, (importer.importBundle(firstZip) as MdImporter.Result.Ok).bookId)
    }

    @Test
    fun `a settings bundle retains archived chapter identities`() = runBlocking {
        val original = seeds()
        val archive = File(context.cacheDir, "settings-bundle.zip")
        MdBundleWriter.write(original.copy(isSettingsBackup = true), archive)

        val restored = importer(md, library).restoreBundle(archive, original.book.bookId, setOf(original.book.bookId))
            as MdImporter.Result.Ok

        assertEquals(original.book.bookId, restored.bookId)
        val chapters = md.chapters().list(restored.bookId)
        assertEquals(original.chapters.map { it.chapterId }, chapters.map { it.chapterId })
        assertTrue(chapters.first().html.contains("md://${chapters.last().chapterId}#deep"))
        assertEquals(chapters.first().chapterId, chapters.last().parentId)
    }

    @Test
    fun `an old settings bundle derives archived chapter ids when reusing a local book`() = runBlocking {
        val original = seeds()
        val archive = File(context.cacheDir, "old-settings-bundle.zip")
        MdBundleWriter.write(original, archive)
        val localBook = original.book.copy(bookId = "local-book", title = "Local edition")
        val localChapter = original.chapters.first().copy(bookId = localBook.bookId, chapterId = "c_local")
        md.books().insert(localBook)
        md.chapters().insertAll(listOf(localChapter))

        val restored = importer(md, library).restoreBundle(archive, original.book.bookId, setOf(original.book.bookId))
            as MdImporter.Result.Ok

        assertTrue(restored.alreadyPresent)
        assertEquals(localBook.bookId, restored.bookId)
        val oldId = MdImporter.chapterId(original.book.bookId, localChapter.ident)
        assertEquals(mapOf(oldId to localChapter.chapterId), restored.chapterAliases)
        assertEquals(localBook, md.books().get(localBook.bookId))
        assertEquals(listOf(localChapter), md.chapters().list(localBook.bookId))
    }

    @Test
    fun `an archive that is not a bundle is refused and leaves nothing behind`() = runBlocking {
        val root = File(context.filesDir, "bundle-${System.nanoTime()}").apply { mkdirs() }
        val archive = File(root, "notes.zip")
        java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("notes.txt"))
            zip.write("hello".toByteArray())
            zip.closeEntry()
        }
        val result = importer(md, library).importBundle(archive)
        assertTrue("a plain archive was imported: $result", result is MdImporter.Result.Fail)
        assertEquals(0, md.books().list().size)
    }

    @Test
    fun `a manifest this build cannot place is refused`() {
        val future = """{"format":"liseur-gitbook","version":2,"chapters":[]}"""
        val error = runCatching { MdBundle.parseManifest(future) }.exceptionOrNull()
        assertTrue("a future version was accepted", error != null)

        val other = """{"format":"epub","version":1,"chapters":[]}"""
        assertNotEquals(
            "another format was accepted",
            null,
            runCatching { MdBundle.parseManifest(other) }.exceptionOrNull(),
        )

        val repeated = """{"format":"liseur-gitbook","version":1,"chapters":[
            {"path":"a.md","html":"a.md.html"},
            {"path":"a.md","html":"a.md.html"}]}"""
        assertNotEquals(
            "a repeated chapter was accepted",
            null,
            runCatching { MdBundle.parseManifest(repeated) }.exceptionOrNull(),
        )
    }
}
