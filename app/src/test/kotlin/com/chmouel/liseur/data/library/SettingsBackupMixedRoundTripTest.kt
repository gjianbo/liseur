package com.chmouel.liseur.data.library

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.AnnotationKind
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.BookAnnotation
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.ReadingProgress
import com.chmouel.liseur.data.db.ReadingSession
import com.chmouel.liseur.data.markdown.MdBackupRepository
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdBundleExporter
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdImporter
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdProgress
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.settings.AppSettingsRepository
import com.chmouel.liseur.data.settings.ReaderPreferencesRepository
import com.chmouel.liseur.data.settings.UserFontRepository
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * An EPUB and a Markdown book through the same settings backup.
 *
 * Each kind has its own round trip already; what neither covers is the archive
 * that holds both. They share one `books.json`, one set of limits and one
 * restore, so a bug here is invisible from either side — a Markdown-only export
 * never notices that the EPUB path re-homed a url, and an EPUB-only export
 * never notices that the Markdown budget was counted separately.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class SettingsBackupMixedRoundTripTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var library: LiseurDatabase
    private lateinit var md: MdDatabase

    private val fingerprint = "0011223344556677"
    private val bookId = sha256(fingerprint.toByteArray()).take(16)
    private val chapterId = "c_" + sha256((bookId + "intro.md").toByteArray()).take(12)

    private val epubUrl = "calibre:uuid-mixed-book"
    private val PASSWORD = "backup password".toCharArray()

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

    // A test may build more than one repository; a second DataStore over the
    // same file is an IO error, so each store gets its own file.
    private var stores = 0
    private fun store(name: String) =
        PreferenceDataStoreFactory.create { folder.newFile("${stores++}-$name") }

    private fun markdownBackup(): MdBackupRepository = MdBackupRepository(
        md,
        MdBundleExporter(File(context.filesDir, "md/bundles").apply { mkdirs() }, md.books(), md.chapters(), md.assets()),
        MdImporter(context, library.bookDao(), md),
    )

    private fun repository(
        scope: CoroutineScope,
        limits: BookArchiveLimits = BookArchiveLimits(),
        /** Only a password export asks for connections; the rest never do. */
        connections: (suspend () -> JSONObject)? = null,
        connectionRestore: ((JSONObject, JSONObject) -> (suspend () -> Unit))? = null,
    ): SettingsBackupRepository =
        SettingsBackupRepository(
            context,
            AppSettingsRepository(store("app.preferences_pb")),
            ReaderPreferencesRepository(store("reader.preferences_pb")),
            UserFontRepository(context, scope, loadCheck = { true }),
            AnnotationBackupRepository(context, library.annotationDao(), library.bookDao()).apply { markdown = md },
            ReadingPositionBackupRepository(
                library.readingProgressDao(),
                library.bookDao(),
                {},
                inTransaction = { work -> library.withTransaction { work() } },
            ),
            CompanionBackupRepository({ error("no companion here") }, library.bookDao(), storeExists = { false }),
            exportConnections = connections ?: { error("Connection backup unavailable") },
            prepareConnectionRestore = connectionRestore ?: { _, _ ->
                suspend { error("Connection restore unavailable") }
            },
            sessions = ReadingSessionBackupRepository(
                library.readingSessionDao(),
                library.bookDao(),
                library.sessionImportSourceDao(),
                inTransaction = { work -> library.withTransaction { work() } },
            ),
            // The EPUB half of the restore lands where the real importer would:
            // the book's own file under its digest, shelved under that url.
            books = BookBackupRepository(context, library.bookDao()) { staged, sha ->
                val target = File(File(context.filesDir, "books").apply { mkdirs() }, "$sha.epub")
                staged.copyTo(target, overwrite = true)
                val book = Book(
                    url = Uri.fromFile(target).toString(),
                    title = "Mixed EPUB",
                    author = "An Author",
                    coverPath = null,
                    source = null,
                    addedAt = 2,
                    lastOpenedAt = null,
                    downloadState = DownloadState.DOWNLOADED,
                    localUri = Uri.fromFile(target).toString(),
                )
                library.bookDao().upsert(book)
                ImportResult.Added(book)
            },
            markdown = markdownBackup(),
            bookLimits = limits,
        )

    /** A real EPUB on this device, with a place, a mark and a session. */
    private fun seedEpub(): File {
        val file = File(folder.root, "mixed.epub")
        context.assets.open("samples/en.epub").use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    private suspend fun seedEpubRows(file: File) {
        val locator = """{"href":"OEBPS/chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.5,"totalProgression":0.5}}"""
        library.bookDao().upsert(
            Book(
                url = epubUrl,
                title = "Mixed EPUB",
                author = "An Author",
                coverPath = null,
                source = null,
                addedAt = 1,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
                localUri = Uri.fromFile(file).toString(),
            ),
        )
        library.readingProgressDao().upsert(ReadingProgress(epubUrl, locator, 0.5, updatedAt = 100, readAt = 90))
        library.annotationDao().upsert(
            BookAnnotation(
                id = "mark-epub",
                bookId = epubUrl,
                kind = AnnotationKind.HIGHLIGHT.name,
                locatorJson = locator,
                text = "a quoted line",
                createdAt = 50,
            ),
        )
        library.readingSessionDao().insert(
            ReadingSession(
                bookUrl = epubUrl,
                startedAt = 1000,
                endedAt = 2000,
                lastCheckpointAt = 2000,
                durationMs = 900,
                idleMs = 100,
                startProgression = 0.1,
                endProgression = 0.5,
            ),
        )
    }

    /** A Markdown book on this device, with a place, a highlight, a ribbon and a session. */
    private suspend fun seedMarkdown() {
        val root = File(context.filesDir, "md/books/$bookId").apply { mkdirs() }
        val src = File(root, "src").apply { mkdirs() }
        File(src, "SUMMARY.md").writeText("- [Intro](intro.md)\n")
        File(src, "intro.md").writeText("# Intro\n\nA paragraph.\n")
        md.books().upsert(
            MdBook(
                bookId = bookId,
                title = "Mixed Bundle",
                author = "Ada Lovelace",
                source = "ZIP",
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
        md.progress().upsert(
            MdProgress(
                bookId = bookId,
                chapterId = chapterId,
                anchor = "r:5:10",
                updatedAt = 1_700_000_000_000,
                selector = "body > p:nth-of-type(1)",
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
        MdShelfBridge(library.bookDao()).register(md.books().get(bookId)!!)
        library.readingSessionDao().insert(
            ReadingSession(
                bookUrl = MdShelfBridge.urlFor(bookId),
                startedAt = 3000,
                endedAt = 4000,
                lastCheckpointAt = 4000,
                durationMs = 800,
            ),
        )
    }

    @Test
    fun `one archive carries both kinds and brings both back`() = runTest {
        val epubFile = seedEpub()
        seedEpubRows(epubFile)
        seedMarkdown()
        val mdUrl = MdShelfBridge.urlFor(bookId)
        val zip = Uri.fromFile(File(folder.root, "mixed.zip"))
        val backup = repository(this)

        val exported = backup.exportTo(zip, includeSessions = true, bookUrls = setOf(epubUrl, mdUrl))
        assertTrue("export failed: $exported", exported is SettingsBackupExportResult.Exported)
        exported as SettingsBackupExportResult.Exported
        assertEquals(1, exported.books)
        assertEquals(1, exported.mdBooks)
        assertEquals(2, exported.sessions)
        assertEquals(2, exported.annotations)

        ZipFile(zip.path).use { archive ->
            val names = archive.entries().asSequence().map { it.name }.toList()
            val epubEntries = names.filter { it.startsWith("books/") && it.endsWith(".epub") }
            val mdEntries = names.filter { it.startsWith("books/") && it.endsWith(".mdz") }
            assertEquals("one entry per kind: $names", 1, epubEntries.size)
            assertEquals("one entry per kind: $names", 1, mdEntries.size)

            val index = JSONObject(archive.getInputStream(archive.getEntry("books.json")).reader().readText())
            val records = index.getJSONArray("books")
            assertEquals(2, records.length())
            val kinds = (0 until records.length()).map { records.getJSONObject(it).optString("kind", "") }
            assertEquals("one markdown record and one EPUB record", 1, kinds.count { it == "markdown" })
            assertEquals(1, kinds.count { it != "markdown" })
            val mdRecord = (0 until records.length())
                .map { records.getJSONObject(it) }
                .single { it.optString("kind", "") == "markdown" }
            assertEquals(mdUrl, mdRecord.getString("book_id"))
            assertEquals(mdEntries.single(), "books/${mdRecord.getString("sha256")}.mdz")

            // Both position files, each holding the place of its own kind.
            val epubPlaces = JSONObject(archive.getInputStream(archive.getEntry("positions.json")).reader().readText())
            assertEquals(1, epubPlaces.getJSONArray("positions").length())
            val mdPlaces = JSONObject(archive.getInputStream(archive.getEntry("md_positions.json")).reader().readText())
            assertEquals(chapterId, mdPlaces.getJSONArray("positions").getJSONObject(0).getString("chapter_id"))
        }

        // The device loses both books: rows, marks, places, sessions and files.
        library.bookDao().deleteByUrls(listOf(epubUrl, mdUrl))
        library.readingProgressDao().forget(epubUrl)
        library.annotationDao().deleteById("mark-epub")
        library.readingSessionDao().deleteForBook(epubUrl)
        library.readingSessionDao().deleteForBook(mdUrl)
        md.books().delete(bookId)
        md.notes().delete("n1")
        md.progress().clear(bookId)
        File(context.filesDir, "md/books/$bookId").deleteRecursively()
        assertTrue(epubFile.delete())

        val inspection = backup.inspect(zip)
        assertTrue("inspection failed: $inspection", inspection is SettingsBackupInspection.Ready)
        val preview = (inspection as SettingsBackupInspection.Ready).preview
        assertEquals(1, preview.bookCount)
        assertEquals(1, preview.booksToImport)
        assertEquals(1, preview.mdBookCount)
        assertEquals(1, preview.mdBooksToImport)
        // One place per kind, counted together.
        assertEquals(2, preview.positionCount)
        assertEquals(2, preview.sessionCount)

        val restored = backup.restore(inspection.archiveId)
        assertTrue("restore failed: $restored", restored is SettingsBackupRestoreResult.Restored)
        restored as SettingsBackupRestoreResult.Restored
        assertEquals("both books restored: $restored", 1, restored.booksImported)
        assertEquals(0, restored.bookFailures)
        assertEquals(1, restored.mdBooksImported)
        assertEquals(0, restored.mdBookFailures)
        assertEquals(2, restored.sessionsAdded)
        assertEquals(2, restored.annotationsAdded)
        assertEquals(2, restored.positionsRestored)

        // The Markdown book comes back under its own id, at its own place.
        assertNotNull("the bundle did not come back", md.books().get(bookId))
        assertEquals("r:5:10", md.progress().get(bookId)?.anchor)
        assertEquals(chapterId, md.progress().get(bookId)?.chapterId)
        assertEquals("A paragraph", md.notes().list(bookId).single().selectedText)
        assertNotNull(library.bookDao().getByUrl(mdUrl))

        // The EPUB is re-homed under its digest, and its marks, place and
        // session follow the alias rather than staying on the old url.
        val epubRow = library.bookDao().allOnce().single { it.title == "Mixed EPUB" }
        val epubSha = sha256(epubFileBytes())
        assertEquals(Uri.fromFile(File(File(context.filesDir, "books"), "$epubSha.epub")).toString(), epubRow.url)
        assertEquals(0.5, library.readingProgressDao().get(epubRow.url)?.totalProgression)
        assertEquals(epubRow.url, library.annotationDao().byId("mark-epub")?.bookId)
        assertEquals(
            setOf(epubRow.url, mdUrl),
            library.readingSessionDao().allOnce().map { it.bookUrl }.toSet(),
        )
    }

    @Test
    fun `the markdown budget is only what the epub left of it`() = runTest {
        val epubFile = seedEpub()
        seedEpubRows(epubFile)
        seedMarkdown()
        // Exactly the EPUB's own size: it fits, and the bundle has nothing left.
        val backup = repository(this, BookArchiveLimits(maxBooksTotalBytes = epubFile.length()))
        val zip = Uri.fromFile(File(folder.root, "over-budget.zip"))

        val exported = backup.exportTo(zip, bookUrls = setOf(epubUrl, MdShelfBridge.urlFor(bookId)))

        assertEquals(SettingsBackupExportResult.Failed(SettingsBackupFailure.TOO_LARGE), exported)
    }

    /** The same shared budget, on the file count instead of the byte total. */
    @Test
    fun `the markdown files are only what the epub left of the file count`() = runTest {
        val epubFile = seedEpub()
        seedEpubRows(epubFile)
        seedMarkdown()
        val urls = setOf(epubUrl, MdShelfBridge.urlFor(bookId))
        // Two slots for two books: the selection fits.
        val roomy = repository(this, BookArchiveLimits(maxBookFiles = 2))
        val fits = roomy.exportTo(Uri.fromFile(File(folder.root, "fits.zip")), bookUrls = urls)

        assertTrue("export failed: $fits", fits is SettingsBackupExportResult.Exported)
        assertEquals(1, (fits as SettingsBackupExportResult.Exported).mdBooks)

        // One slot: the EPUB takes it, so the bundle has no file left and the
        // archive would not be readable back against a limit of one.
        val tight = repository(this, BookArchiveLimits(maxBookFiles = 1))
        val exported = tight.exportTo(Uri.fromFile(File(folder.root, "over-count.zip")), bookUrls = urls)

        assertEquals(SettingsBackupExportResult.Failed(SettingsBackupFailure.TOO_LARGE), exported)
    }

    /**
     * A password only ever encrypts `connections.json`, so the question is
     * whether the books ride along untouched: the archive still holds the
     * bundle, a restore without the password brings nothing back, and the same
     * restore with it brings the Markdown book back.
     */
    @Test
    fun `a password archive carries the markdown book too`() = runTest {
        seedMarkdown()
        val mdUrl = MdShelfBridge.urlFor(bookId)
        val zip = Uri.fromFile(File(folder.root, "encrypted.zip"))
        val backup = repository(
            this,
            connections = { JSONObject().put("version", 1).put("account", JSONObject.NULL)
                .put("kosync", JSONObject.NULL).put("keys", JSONObject()).put("gemini", JSONObject.NULL) },
            connectionRestore = { _, _ -> suspend { } },
        )

        val exported = backup.exportTo(zip, password = PASSWORD, bookUrls = setOf(mdUrl))
        assertTrue("export failed: $exported", exported is SettingsBackupExportResult.Exported)
        ZipFile(zip.path).use { archive ->
            assertNotNull("the archive should be encrypted", archive.getEntry("connections.enc.json"))
            val mdEntries = archive.entries().asSequence().map { it.name }
                .filter { it.startsWith("books/") && it.endsWith(".mdz") }.toList()
            assertEquals(1, mdEntries.size)
        }

        dropMarkdown()

        val first = backup.inspect(zip) as SettingsBackupInspection.Ready
        assertEquals(
            SettingsBackupRestoreResult.Failed(SettingsBackupFailure.PASSWORD),
            backup.restore(first.archiveId),
        )
        assertEquals("a refused restore must not import the book", null, md.books().get(bookId))

        val second = backup.inspect(zip) as SettingsBackupInspection.Ready
        val restored = backup.restore(second.archiveId, PASSWORD)
        assertTrue("restore failed: $restored", restored is SettingsBackupRestoreResult.Restored)
        restored as SettingsBackupRestoreResult.Restored
        assertEquals(1, restored.mdBooksImported)
        assertEquals(0, restored.mdBookFailures)
        assertNotNull(md.books().get(bookId))
    }

    /**
     * The other direction of the same restore: the device still has the book.
     *
     * A restore must not shelve a second copy of it, and must not drag the
     * reader back to where the archive says they were — the place already moved
     * on this device and it wins.
     */
    @Test
    fun `a markdown book the device already holds is not a second copy`() = runTest {
        seedMarkdown()
        val mdUrl = MdShelfBridge.urlFor(bookId)
        val zip = Uri.fromFile(File(folder.root, "already-there.zip"))
        val backup = repository(this)

        val exported = backup.exportTo(zip, bookUrls = setOf(mdUrl))
        assertTrue("export failed: $exported", exported is SettingsBackupExportResult.Exported)

        // Reading continued after the backup: this place is newer than the one
        // the archive carries and must survive the restore.
        md.progress().upsert(
            MdProgress(
                bookId = bookId,
                chapterId = chapterId,
                anchor = "r:40:45",
                updatedAt = 1_800_000_000_000,
                selector = "body > p:nth-of-type(9)",
            ),
        )

        val inspection = backup.inspect(zip) as SettingsBackupInspection.Ready
        assertEquals(1, inspection.preview.mdBookCount)
        assertEquals("the book is already here", 0, inspection.preview.mdBooksToImport)

        val restored = backup.restore(inspection.archiveId)
        assertTrue("restore failed: $restored", restored is SettingsBackupRestoreResult.Restored)
        restored as SettingsBackupRestoreResult.Restored
        assertEquals(0, restored.mdBooksImported)
        assertEquals(1, restored.mdBooksAlreadyPresent)
        assertEquals(0, restored.mdBookFailures)

        assertEquals("a second copy was shelved", 1, md.books().list().size)
        assertEquals("the newer local place was overwritten", "r:40:45", md.progress().get(bookId)?.anchor)
    }

    /**
     * A bundle that arrived short.
     *
     * `books.json` says how big each entry is, and a `books/…mdz` that does not
     * measure up is a torn archive: it is refused before anything is imported,
     * rather than becoming a book with half its chapters.
     */
    @Test
    fun `a truncated markdown entry is refused, not half imported`() = runTest {
        seedMarkdown()
        val mdUrl = MdShelfBridge.urlFor(bookId)
        val zip = Uri.fromFile(File(folder.root, "whole.zip"))
        val backup = repository(this)
        assertTrue(backup.exportTo(zip, bookUrls = setOf(mdUrl)) is SettingsBackupExportResult.Exported)

        val damaged = File(folder.root, "torn.zip")
        ZipFile(zip.path).use { source ->
            ZipOutputStream(damaged.outputStream()).use { out ->
                for (entry in source.entries()) {
                    val bytes = source.getInputStream(entry).readBytes()
                    val kept = if (entry.name.endsWith(".mdz")) bytes.copyOf(bytes.size - 64) else bytes
                    out.putNextEntry(ZipEntry(entry.name))
                    out.write(kept)
                    out.closeEntry()
                }
            }
        }
        dropMarkdown()

        val inspection = backup.inspect(Uri.fromFile(damaged))

        assertEquals(
            SettingsBackupInspection.Failed(SettingsBackupFailure.INVALID_ARCHIVE),
            inspection,
        )
        assertEquals("a refused archive must not import anything", null, md.books().get(bookId))
    }

    /** The device loses the Markdown book: rows, marks, place, bundle and shelf stub. */
    private suspend fun dropMarkdown() {
        library.bookDao().deleteByUrls(listOf(MdShelfBridge.urlFor(bookId)))
        md.books().delete(bookId)
        md.notes().delete("n1")
        md.progress().clear(bookId)
        File(context.filesDir, "md/books/$bookId").deleteRecursively()
    }

    private fun epubFileBytes(): ByteArray = context.assets.open("samples/en.epub").use { it.readBytes() }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
