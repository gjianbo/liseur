package com.chmouel.liseur.data.remote

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.Data
import androidx.work.ListenableWorker.Result as WorkResult
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import com.chmouel.liseur.AppContainer
import com.chmouel.liseur.LiseurApplication
import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.BookFingerprintRow
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.db.WorkAlias
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdBundleExporter
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdSource
import java.io.File
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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
import sun.misc.Unsafe

/**
 * The upload confirmation of a Markdown book writes the accepted bundle's
 * digest next to the catalog link, for a fresh upload and for a duplicate the
 * server already had. An account switch while the request is in flight writes
 * neither.
 */
@Config(sdk = [35], application = Application::class)
@RunWith(RobolectricTestRunner::class)
class BookUploadWorkerMarkdownTest {

    private lateinit var context: Application
    private lateinit var container: AppContainer
    private lateinit var workerApp: LiseurApplication
    private lateinit var server: MockWebServer
    private lateinit var root: File
    private lateinit var accountKey: String
    private lateinit var digest: String
    private var bundleBytes: Long = 0

    private val bookId = "b1"
    private val url get() = MdShelfBridge.urlFor(bookId)
    private val uploadStatus = AtomicInteger(201)
    private val switchAccountOnUpload = AtomicBoolean(false)
    private val uploadRequests = AtomicInteger(0)

    @Before
    fun open() = runBlocking {
        CredentialCipher.keyForTesting = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        context = ApplicationProvider.getApplicationContext()
        runCatching { WorkManager.getInstance(context) }.getOrElse {
            WorkManager.initialize(context, Configuration.Builder().setExecutor { it.run() }.build())
        }
        container = AppContainer(context)
        workerApp = allocateApplication()
        injectContainer(workerApp, container)
        attachSelf(workerApp, context)
        server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = route(request)
        }
        root = File(context.cacheDir, "md-upload-${System.nanoTime()}").apply { mkdirs() }
        seedSource(root)
        seedBook()
        val base = baseUrl()
        container.database.remoteServerDao().upsert(
            RemoteServer(
                kind = ServerKind.LISEUR_SYNC,
                baseUrl = base,
                username = "ada",
                passwordCipher = null,
                apiKeyCipher = null,
                accountId = "device-1",
                userId = null,
                koboTokenCipher = null,
                canDownload = true,
                addedAt = 1,
                catalogSyncedAt = null,
                positionSyncedAt = null,
                syncToken = null,
                liseurTokenCipher = CredentialCipher.encrypt("device-secret"),
                liseurAccountId = "acct-1",
                syncCursorSeq = 0,
            ),
        )
        accountKey = container.remoteAccount.current()!!.accountKey
        val probe = File(root, "probe.zip")
        val snapshot = container.mdBundleExporter.writeUploadSnapshot(container.mdDatabase.books().get(bookId)!!, probe)
        assertTrue("snapshot failed: $snapshot", snapshot is MdBundleExporter.Result.Ok)
        val output = (snapshot as MdBundleExporter.Result.Ok).output
        digest = output.sha256
        bundleBytes = output.bytes
    }

    @After
    fun close() {
        container.applicationScope.cancel()
        server.close()
        CredentialCipher.keyForTesting = null
    }

    private fun baseUrl(): String = server.url("/").toString().trimEnd('/')

    private fun seedSource(dir: File) {
        val src = File(dir, "src").apply { mkdirs() }
        File(src, "SUMMARY.md").writeText("- [Intro](chapters/01.md)\n- [Next](chapters/02.md)\n")
        File(src, "chapters").mkdirs()
        File(src, "chapters/01.md").writeText("# Intro\n\nFirst chapter.\n")
        File(src, "chapters/02.md").writeText("# Next\n\nSecond chapter.\n")
    }

    private suspend fun seedBook() {
        container.mdDatabase.books().upsert(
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
        container.mdDatabase.chapters().upsertAll(
            listOf(
                MdChapter("c1", bookId, orderSort = 0, ident = "chapters/01.md", title = "Intro",
                    markdown = "# Intro\n\nFirst chapter.\n", html = "<h1>Intro</h1>", anchor = "a0"),
                MdChapter("c2", bookId, orderSort = 1, ident = "chapters/02.md", title = "Next",
                    markdown = "# Next\n\nSecond chapter.\n", html = "<h1>Next</h1>", anchor = "a1"),
            ),
        )
        container.database.bookDao().upsert(
            Book(
                url = url,
                title = "A book",
                author = "Ada",
                coverPath = null,
                source = MdShelfBridge.SOURCE,
                addedAt = 1_000,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
                fileModifiedAt = 4_242L,
            ),
        )
    }

    private fun route(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        return when {
            request.method == "POST" && path == "/v1/folders/f-1/books" -> {
                uploadRequests.incrementAndGet()
                if (switchAccountOnUpload.get()) {
                    runBlocking { container.remoteAccount.disconnect() }
                }
                val code = uploadStatus.get()
                MockResponse(
                    code = code,
                    body = """{"book_id":"b-9","folder_id":"f-1","duplicate":${code == 200}}""",
                )
            }
            else -> MockResponse(code = 404, body = """{"error":"not found"}""")
        }
    }

    private suspend fun upload(): WorkResult {
        val input = Data.Builder()
            .putString(BookUploadRepository.KEY_BOOK_URL, url)
            .putString(BookUploadRepository.KEY_FOLDER_ID, "f-1")
            .putString(BookUploadRepository.KEY_ACCOUNT_KEY, accountKey)
            .build()
        val worker = TestListenableWorkerBuilder<BookUploadWorker>(workerApp)
            .setInputData(input)
            .build()
        return worker.doWork()
    }

    @Test
    fun `a fresh upload links the book and saves the accepted bundle digest`() = runBlocking {
        uploadStatus.set(201)

        val result = upload()

        assertTrue("result = $result", result is WorkResult.Success)
        assertEquals(1, uploadRequests.get())
        assertEquals("b-9", container.database.bookDao().getByUrl(url)!!.remoteUuid)
        val row = container.database.workIdentityDao().fingerprint(url)
        assertNotNull("the accepted digest should be saved", row)
        assertEquals(digest, row!!.sha256)
        assertEquals("", row.partialMd5)
        assertEquals(bundleBytes, row.fileSize)
        assertEquals(4_242L, row.fileModifiedAt)
    }

    @Test
    fun `a duplicate upload links the book and saves the same digest`() = runBlocking {
        uploadStatus.set(200)

        val result = upload()

        assertTrue("result = $result", result is WorkResult.Success)
        assertEquals(1, uploadRequests.get())
        assertEquals("b-9", container.database.bookDao().getByUrl(url)!!.remoteUuid)
        val row = container.database.workIdentityDao().fingerprint(url)
        assertNotNull("a duplicate confirmation still proves the edition", row)
        assertEquals(digest, row!!.sha256)
        assertEquals(bundleBytes, row.fileSize)
    }

    @Test
    fun `an account switch while the bundle is in flight links nothing and saves no digest`() = runBlocking {
        uploadStatus.set(201)
        switchAccountOnUpload.set(true)

        val result = upload()

        assertTrue("result = $result", result is WorkResult.Failure)
        assertEquals(1, uploadRequests.get())
        assertNull(container.database.bookDao().getByUrl(url)!!.remoteUuid)
        assertNull(container.database.workIdentityDao().fingerprint(url))
    }

    @Test
    fun `a markdown book already bound to a work is not uploaded again`() = runBlocking {
        container.database.workIdentityDao().upsert(
            BookFingerprintRow(url, digest, "", bundleBytes, 4_242L, 1),
        )
        container.database.workIdentityDao().upsert(
            WorkAlias(url, accountKey, "work-1", WorkAlias.HIGH, editionSha = digest, resolvedAt = 1),
        )

        val result = upload()

        assertTrue("result = $result", result is WorkResult.Success)
        assertEquals(0, uploadRequests.get())
    }

    @Test
    fun `a re-export with a different digest than the recorded edition is not uploaded`() = runBlocking {
        container.database.workIdentityDao().upsert(
            BookFingerprintRow(url, "another-edition".repeat(4), "", 1, 4_242L, 1),
        )

        val result = upload()

        assertTrue("result = $result", result is WorkResult.Failure)
        assertEquals(0, uploadRequests.get())
        assertNull(container.database.bookDao().getByUrl(url)!!.remoteUuid)
    }

    private fun allocateApplication(): LiseurApplication {
        val field = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null) as Unsafe
        return unsafe.allocateInstance(LiseurApplication::class.java) as LiseurApplication
    }

    private fun injectContainer(app: LiseurApplication, container: AppContainer) {
        val field = LiseurApplication::class.java.getDeclaredField("container")
        field.isAccessible = true
        field.set(app, container)
    }

    private fun attachSelf(app: LiseurApplication, base: Context) {
        val self = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = app
        }
        val field = ContextWrapper::class.java.getDeclaredField("mBase")
        field.isAccessible = true
        field.set(app, self)
    }
}
