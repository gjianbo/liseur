package com.chmouel.liseur.data.liseursync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.WorkAlias
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdBundle
import com.chmouel.liseur.data.markdown.MdBundleExporter
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdImporter
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdSource
import com.chmouel.liseur.data.remote.AccountWriteGate
import com.chmouel.liseur.data.remote.RemoteCredentials
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Restoring the upload digest of an older Markdown book.
 *
 * The digest is only written when the catalog, the work binding and the bytes
 * rebuilt from this device's copy agree. A mismatch leaves the book alone, a
 * recoverable failure is handed back for the next run, and an account other
 * than the one that bound the book cannot touch it.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdBundleFingerprintRepairTest {

    private lateinit var context: Context
    private lateinit var md: MdDatabase
    private lateinit var library: LiseurDatabase
    private lateinit var server: MockWebServer
    private lateinit var root: File
    private lateinit var exporter: MdBundleExporter
    private lateinit var importer: MdImporter
    private lateinit var gate: AccountWriteGate

    private val account = "acct-1"
    private val otherAccount = "acct-2"
    private val work = "work-a"
    private val bookId = "b1"
    private val catalogId = "catalog-1"
    private val url get() = MdShelfBridge.urlFor(bookId)
    private lateinit var digest: String
    private var bundleBytes: Long = 0

    private val repairer: MdBundleFingerprintRepair by lazy {
        MdBundleFingerprintRepair(
            md = md,
            library = library,
            importer = importer,
            exporter = exporter,
            cacheDir = File(root, "cache").apply { mkdirs() },
            http = LiseurSyncHttp(),
            gate = gate,
        )
    }

    @Before
    fun open() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
        library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        root = File(context.cacheDir, "md-repair-${System.nanoTime()}").apply { mkdirs() }
        seedSource(root)
        exporter = MdBundleExporter(File(root, "bundles").apply { mkdirs() }, md.books(), md.chapters(), md.assets())
        importer = MdImporter(context, library.bookDao(), md)
        gate = AccountWriteGate()
        seedBook()
        val probe = File(root, "probe.zip")
        val snapshot = exporter.writeUploadSnapshot(md.books().get(bookId)!!, probe)
        assertTrue("snapshot failed: $snapshot", snapshot is MdBundleExporter.Result.Ok)
        val output = (snapshot as MdBundleExporter.Result.Ok).output
        digest = output.sha256
        bundleBytes = output.bytes
    }

    @After
    fun close() {
        server.close()
        md.close()
        library.close()
    }

    private fun seedSource(dir: File) {
        val src = File(dir, "src").apply { mkdirs() }
        File(src, "SUMMARY.md").writeText("- [Intro](chapters/01.md)\n- [Next](chapters/02.md)\n")
        File(src, "chapters").mkdirs()
        File(src, "chapters/01.md").writeText("# Intro\n\nFirst chapter.\n")
        File(src, "chapters/02.md").writeText("# Next\n\nSecond chapter.\n")
    }

    private suspend fun seedBook() {
        md.books().upsert(
            MdBook(
                bookId = bookId,
                title = "A book",
                author = "Ada",
                source = MdSource.ZIP.name,
                rootPath = root.absolutePath,
                chapterCount = 2,
                importedAt = 1_000,
                sourceFingerprint = "fp-old",
            ),
        )
        md.chapters().upsertAll(
            listOf(
                MdChapter("c1", bookId, orderSort = 0, ident = "chapters/01.md", title = "Intro",
                    markdown = "# Intro\n\nFirst chapter.\n", html = "<h1>Intro</h1>", anchor = "a0"),
                MdChapter("c2", bookId, orderSort = 1, ident = "chapters/02.md", title = "Next",
                    markdown = "# Next\n\nSecond chapter.\n", html = "<h1>Next</h1>", anchor = "a1"),
            ),
        )
        md.notes().upsert(
            MdNote(
                noteId = "n1",
                bookId = bookId,
                chapterId = "c1",
                anchor = "r:1:2",
                kind = "HIGHLIGHT",
                selectedText = "First chapter",
                chapter = "Intro",
                ownerAccount = account,
            ),
        )
        library.bookDao().upsert(
            Book(
                url = url,
                title = "A book",
                author = "Ada",
                coverPath = null,
                source = MdShelfBridge.SOURCE,
                addedAt = 1_000,
                lastOpenedAt = null,
                remoteUuid = catalogId,
                downloadState = DownloadState.DOWNLOADED,
                fileModifiedAt = 4_242,
            ),
        )
    }

    private suspend fun bind(
        peer: String = account,
        editionSha: String? = digest,
        workId: String = work,
    ) {
        library.workIdentityDao().upsert(
            WorkAlias(
                bookUrl = url,
                peerId = peer,
                workId = workId,
                confidence = WorkAlias.HIGH,
                editionSha = editionSha,
                resolvedAt = 1,
            ),
        )
    }

    private fun baseUrl(): String = server.url("/").toString().trimEnd('/')

    private fun catalog(
        bookId: String = catalogId,
        status: String = "active",
        mediaType: String = MdBundle.MEDIA_TYPE,
        sha: String = digest,
        sizeBytes: Long = bundleBytes,
    ): MockResponse = MockResponse(
        code = 200,
        body = JSONObject()
            .put("book_id", bookId)
            .put("status", status)
            .put("media_type", mediaType)
            .put("sha256", sha)
            .put("size_bytes", sizeBytes)
            .toString(),
    )

    private suspend fun repair(onlyBookUrl: String? = null, epoch: Long = gate.epoch()): IOException? =
        repairer.repair(baseUrl(), RemoteCredentials.Anonymous, account, onlyBookUrl, epoch)

    @Test
    fun `an old uploaded book gets its digest back when all evidence agrees`() = runBlocking {
        bind()
        server.enqueue(catalog(sizeBytes = bundleBytes + 7))
        val before = md.books().get(bookId)

        assertNull(repair())

        val row = library.workIdentityDao().fingerprint(url)!!
        assertEquals(digest, row.sha256)
        assertEquals("", row.partialMd5)
        assertEquals(bundleBytes, row.fileSize)
        assertEquals(4_242L, row.fileModifiedAt)
        assertEquals(before, md.books().get(bookId))
        assertEquals(catalogId, library.bookDao().getByUrl(url)!!.remoteUuid)
        assertEquals("work-a", library.workIdentityDao().alias(url, account)!!.workId)
        val note = md.notes().list(bookId).single()
        assertEquals("n1", note.noteId)
        assertEquals("c1", note.chapterId)
        assertEquals("r:1:2", note.anchor)
        assertEquals(account, note.ownerAccount)
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/books/$catalogId", request.url.encodedPath)
    }

    @Test
    fun `an imported edition matching the catalog keeps the catalog size`() = runBlocking {
        bind()
        md.books().upsert(md.books().get(bookId)!!.copy(bundleSha256 = digest))
        server.enqueue(catalog(sizeBytes = 9_876))

        assertNull(repair())

        val row = library.workIdentityDao().fingerprint(url)!!
        assertEquals(digest, row.sha256)
        assertEquals(9_876L, row.fileSize)
    }

    @Test
    fun `a repaired book is left alone on the next run without asking the catalog again`() = runBlocking {
        bind()
        server.enqueue(catalog())
        assertNull(repair())
        val first = library.workIdentityDao().fingerprint(url)!!
        assertEquals("/v1/books/$catalogId", server.takeRequest(1, TimeUnit.SECONDS)!!.url.encodedPath)

        assertNull(repair())

        assertEquals(first, library.workIdentityDao().fingerprint(url))
        assertNull(server.takeRequest(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `a catalog failure is returned for a retry and the next run succeeds`() = runBlocking {
        bind()
        server.enqueue(MockResponse(code = 500, body = """{"error":"temporarily unavailable"}"""))

        val failure = repair()

        assertNotNull("the transient failure should be kept for retry", failure)
        assertNull(library.workIdentityDao().fingerprint(url))
        assertEquals(bookId, md.books().get(bookId)!!.bookId)

        server.enqueue(catalog())
        assertNull(repair())
        assertEquals(digest, library.workIdentityDao().fingerprint(url)!!.sha256)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a missing local snapshot is retried once the source is back`() = runBlocking {
        bind()
        val original = md.books().get(bookId)!!
        val missing = File(root, "gone")
        md.books().upsert(original.copy(rootPath = missing.absolutePath))
        server.enqueue(catalog())

        val failure = repair()

        assertTrue("a missing snapshot is a recoverable failure", failure is IOException)
        assertNull(library.workIdentityDao().fingerprint(url))

        md.books().upsert(original)
        server.enqueue(catalog())
        assertNull(repair())
        assertEquals(digest, library.workIdentityDao().fingerprint(url)!!.sha256)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `another account's binding does not qualify the book`() = runBlocking {
        bind(peer = otherAccount)

        assertNull(repair())

        assertNull(library.workIdentityDao().fingerprint(url))
        assertNull(server.takeRequest(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `an account switch after the epoch was read writes nothing`() = runBlocking {
        bind()
        server.enqueue(catalog())
        val staleEpoch = gate.epoch()
        gate.switching { }

        assertNull(repair(epoch = staleEpoch))

        assertNull(library.workIdentityDao().fingerprint(url))
        assertNull(server.takeRequest(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `a catalog edition that differs from the binding leaves the book alone`() = runBlocking {
        bind(editionSha = digest)
        val foreign = "f".repeat(64)
        server.enqueue(catalog(sha = foreign))

        assertNull(repair())

        assertNull(library.workIdentityDao().fingerprint(url))
        assertEquals(catalogId, library.bookDao().getByUrl(url)!!.remoteUuid)
        assertEquals(1, md.notes().list(bookId).size)
    }

    @Test
    fun `a catalog that is not an active bundle does not qualify`() = runBlocking {
        bind()
        server.enqueue(catalog(status = "missing"))

        assertNull(repair())
        assertNull(library.workIdentityDao().fingerprint(url))

        server.enqueue(catalog(mediaType = "application/epub+zip"))
        assertNull(repair())
        assertNull(library.workIdentityDao().fingerprint(url))
    }

    @Test
    fun `local bytes that disagree with the catalog are remembered as a mismatch`() = runBlocking {
        val foreign = "e".repeat(64)
        bind(editionSha = foreign)
        server.enqueue(catalog(sha = foreign))

        assertNull(repair())
        assertNull(library.workIdentityDao().fingerprint(url))

        assertNull(repair())
        assertEquals("no second catalog request for the same mismatched snapshot", 1, server.requestCount)
    }

    @Test
    fun `imported bytes that disagree with the catalog are remembered as a mismatch`() = runBlocking {
        bind()
        md.books().upsert(md.books().get(bookId)!!.copy(bundleSha256 = "d".repeat(64)))
        server.enqueue(catalog())

        assertNull(repair())
        assertNull(library.workIdentityDao().fingerprint(url))

        assertNull(repair())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a single-book repair only looks at the book it was asked for`() = runBlocking {
        bind()
        server.enqueue(catalog())

        assertNull(repair(onlyBookUrl = url))

        assertEquals(digest, library.workIdentityDao().fingerprint(url)!!.sha256)
    }

    @Test
    fun `a book without a catalog id or binding makes no request`() = runBlocking {
        bind()
        library.bookDao().upsert(library.bookDao().getByUrl(url)!!.copy(remoteUuid = null))

        assertNull(repair())
        assertNull(library.workIdentityDao().fingerprint(url))
        assertNull(server.takeRequest(300, TimeUnit.MILLISECONDS))
    }
}
