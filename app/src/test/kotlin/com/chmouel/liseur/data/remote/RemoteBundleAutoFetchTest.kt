package com.chmouel.liseur.data.remote

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.await
import com.chmouel.liseur.data.calibre.BookDownloadRepository
import com.chmouel.liseur.data.calibre.BulkBundle
import com.chmouel.liseur.data.calibre.BulkDownloadStore
import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.BookFingerprintRow
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.library.BookRemoval
import com.chmouel.liseur.data.markdown.MdBundle
import com.chmouel.liseur.data.markdown.MdShelfBridge
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FORK(gjianbo/liseur): what a catalog refresh does about the Markdown
 * bundles the server lists and this device does not hold.
 *
 * The candidates come from what the refresh already read — the
 * short-circuit's changes or the walk's pages — never from a second
 * catalog traversal. "Here already" is the same two-part criterion
 * `unownedBundles()` uses, and one round is capped at 3 books / 200 MB.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class RemoteBundleAutoFetchTest {

    private lateinit var db: LiseurDatabase

    @Before
    fun open() {
        CredentialCipher.keyForTesting =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<android.app.Application>(),
            LiseurDatabase::class.java,
        ).build()
    }

    @After
    fun close() {
        db.close()
        CredentialCipher.keyForTesting = null
    }

    // --- A-1 / A-2: the short-circuit path queues from changes.books ---------

    @Test
    fun `a bundle in an incremental changes page is queued once with its id and digest`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val bundle = bundle("bundle-1", sha = "aa11", size = 1024)
        val catalog = CountingCatalog(
            changes = CatalogChanges("c1", false, listOf(bundle), emptyList()),
        )
        val capture = QueueCapture()
        val repo = repository(catalog, capture.autoFetch())

        assertTrue(repo.refresh().completed)

        assertEquals(1, capture.queued.size)
        assertEquals("bundle-1", capture.queued.single().bookId)
        assertEquals("aa11", capture.queued.single().sha256)
        assertEquals(db.remoteServerDao().get()!!.accountKey, capture.queued.single().accountKey)
        assertEquals(listOf(1), capture.records)
        assertEquals("the short circuit must not walk the catalog", 0, catalog.allBooksCalls)
    }

    @Test
    fun `candidates are persisted before the cursor and removed entries are dropped`() = runTest {
        connect()
        val first = bundle("bundle-kept", sha = "aa11")
        val removed = bundle("bundle-removed", sha = "bb22")
        val catalog = CountingCatalog(changes = CatalogChanges("c1", false, listOf(first, removed), emptyList()))
        var enabled = false
        var saved = emptyList<RemoteBook>()
        val queued = mutableListOf<String>()
        val autoFetch = BundleAutoFetch(
            enabled = { enabled },
            enqueue = { id, _, _ -> queued += id },
            loadCandidates = { saved },
            saveCandidates = { _, candidates ->
                if (!enabled) assertEquals(null, db.remoteServerDao().get()!!.catalogCursor)
                saved = candidates
            },
        )
        assertTrue(repository(catalog, autoFetch).refresh().completed)
        assertEquals("c1", db.remoteServerDao().get()!!.catalogCursor)

        catalog.changes = CatalogChanges("c2", false, emptyList(), listOf(removed.remoteId))
        enabled = true
        assertTrue(repository(catalog, autoFetch).refresh().completed)
        assertEquals(listOf(first.remoteId), queued)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `a full walk reads the catalog once and queues the bundle it saw`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val bundle = bundle("bundle-1", sha = "aa11", size = 1024)
        val catalog = CountingCatalog(pages = listOf(listOf(bundle)))
        val capture = QueueCapture()

        assertTrue(repository(catalog, capture.autoFetch()).refresh().completed)

        assertEquals(1, catalog.allBooksCalls)
        assertEquals(listOf("bundle-1"), capture.queued.map { it.bookId })
    }

    // --- A-3: both ways a bundle is already held ----------------------------

    @Test
    fun `a bundle a shelf row is linked to is not queued again`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val bundle = bundle("bundle-1", sha = "aa11")
        mdRow("md:book-1", title = "Harness Engineering", remoteUuid = "bundle-1")
        val capture = QueueCapture()

        val result = repository(CountingCatalog(pages = listOf(listOf(bundle))), capture.autoFetch()).refresh()

        assertTrue(result.completed)
        assertTrue(capture.queued.isEmpty())
    }

    @Test
    fun `a bundle whose digest a Markdown row already records is not queued again`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val bundle = bundle("bundle-1", sha = "aa11")
        mdRow("md:book-1", title = "Harness Engineering")
        db.workIdentityDao().upsert(
            BookFingerprintRow(
                bookUrl = "md:book-1",
                sha256 = "AA11",
                partialMd5 = "",
                fileSize = 0,
                fileModifiedAt = null,
                computedAt = 1,
            ),
        )
        val capture = QueueCapture()

        val result = repository(CountingCatalog(pages = listOf(listOf(bundle))), capture.autoFetch()).refresh()

        assertTrue(result.completed)
        assertTrue(capture.queued.isEmpty())
    }

    // --- A-4: an ordinary catalog entry is not a bundle ----------------------

    @Test
    fun `an entry that is not a Markdown bundle never enters the bundle queue`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val epub = book("epub-1")
        val capture = QueueCapture()

        assertTrue(repository(CountingCatalog(pages = listOf(listOf(epub))), capture.autoFetch()).refresh().completed)

        assertTrue(capture.queued.isEmpty())
        assertNotNull(db.bookDao().getByUrl(ServerKind.LISEUR_SYNC.remoteUrl("epub-1")))
    }

    // --- A-5: unownedBundles() and the refresh's collection agree ------------

    @Test
    fun `unownedBundles and the refresh collect exactly the same remote ids`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        mdRow("md:linked", title = "Linked", remoteUuid = "bundle-linked")
        mdRow("md:digest", title = "Digest")
        db.workIdentityDao().upsert(
            BookFingerprintRow(
                bookUrl = "md:digest",
                sha256 = "DD11",
                partialMd5 = "",
                fileSize = 0,
                fileModifiedAt = null,
                computedAt = 1,
            ),
        )
        val listed = listOf(
            bundle("bundle-linked", sha = "L1"),
            bundle("bundle-digest", sha = "dd11"),
            bundle("bundle-free-1", sha = "F1"),
            bundle("bundle-free-2", sha = "F2"),
        )
        val catalog = CountingCatalog(pages = listOf(listed))
        val capture = QueueCapture()
        val repo = repository(catalog, capture.autoFetch())

        val fromUnowned = repo.unownedBundles().map { it.remoteId }.toSet()
        repo.refresh()
        val fromRefresh = capture.queued.map { it.bookId }.toSet()

        assertEquals(setOf("bundle-free-1", "bundle-free-2"), fromUnowned)
        assertEquals(fromUnowned, fromRefresh)
    }

    // --- A-6: the cap, by sizeBytes ascending --------------------------------

    @Test
    fun `a round takes the three smallest and the fourth waits for the next refresh`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val one = bundle("b-1", sha = "s1", size = 1L * MB)
        val two = bundle("b-2", sha = "s2", size = 2L * MB)
        val three = bundle("b-3", sha = "s3", size = 3L * MB)
        val four = bundle("b-4", sha = "s4", size = 4L * MB)
        val catalog = CountingCatalog(pages = listOf(listOf(four, three, two, one)))
        val capture = QueueCapture()
        val repo = repository(catalog, capture.autoFetch())

        repo.refresh()
        assertEquals(setOf("b-1", "b-2", "b-3"), capture.queued.map { it.bookId }.toSet())
        assertEquals(3, capture.queued.size)

        // The three got downloaded: their catalog digest is now recorded
        // against the md row the importer made.
        listOf(one, two, three).forEach { b ->
            mdRow("md:${b.remoteId}", title = b.remoteId)
            db.workIdentityDao().upsert(
                BookFingerprintRow(
                    bookUrl = "md:${b.remoteId}",
                    sha256 = b.sha256!!.uppercase(),
                    partialMd5 = "",
                    fileSize = 0,
                    fileModifiedAt = null,
                    computedAt = 1,
                ),
            )
        }
        capture.queued.clear()
        capture.records.clear()

        repo.refresh()

        assertEquals("the fourth is still a candidate on the next refresh", listOf("b-4"), capture.queued.map { it.bookId })
    }

    @Test
    fun `a round stops at 200 MB even when the book count allows more`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val a = bundle("b-60a", sha = "s1", size = 60L * MB)
        val b = bundle("b-60b", sha = "s2", size = 60L * MB)
        val c = bundle("b-100", sha = "s3", size = 100L * MB)
        val capture = QueueCapture()

        repository(CountingCatalog(pages = listOf(listOf(a, b, c))), capture.autoFetch()).refresh()

        assertEquals(setOf("b-60a", "b-60b"), capture.queued.map { it.bookId }.toSet())
        assertEquals(2, capture.queued.size)
    }

    // --- A-11: a walk that stopped short never queues ------------------------

    @Test
    fun `an incomplete walk does not queue the bundles it did see`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val bundle = bundle("bundle-1", sha = "aa11")
        val capture = QueueCapture()

        val result = repository(
            CountingCatalog(pages = listOf(listOf(bundle)), complete = false),
            capture.autoFetch(),
        ).refresh()

        assertTrue(capture.queued.isEmpty())
        assertEquals(CatalogRefresh.None, result)
    }

    // --- A-12: no third exclusion -------------------------------------------

    @Test
    fun `a Markdown row with the same title does not stop the bundle being queued`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val bundle = bundle("bundle-1", sha = "aa11", title = "Harness Engineering")
        // Same title, no remote_uuid, no digest: neither of the two criteria
        // says this device holds it.
        mdRow("md:other", title = "Harness Engineering")
        val catalog = CountingCatalog(pages = listOf(listOf(bundle)))
        val capture = QueueCapture()
        val repo = repository(catalog, capture.autoFetch())

        repo.refresh()

        assertEquals(listOf("bundle-1"), capture.queued.map { it.bookId })
        assertEquals(
            repo.unownedBundles().map { it.remoteId }.toSet(),
            capture.queued.map { it.bookId }.toSet(),
        )
    }

    // --- the switch ----------------------------------------------------------

    @Test
    fun `with the switch off nothing is queued`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val bundle = bundle("bundle-1", sha = "aa11")
        val capture = QueueCapture()

        repository(
            CountingCatalog(pages = listOf(listOf(bundle))),
            capture.autoFetch(enabled = false),
        ).refresh()

        assertTrue(capture.queued.isEmpty())
        assertTrue(capture.records.isEmpty())
    }

    // --- dev-2 B1: the switch off must not lose the bundle ------------------

    @Test
    fun `a bundle skipped while the switch is off is queued after the switch is turned back on`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val bundle = bundle("bundle-1", sha = "aa11", size = 1024)
        val catalog = CountingCatalog(changes = CatalogChanges("c1", false, listOf(bundle), emptyList()))
        var enabled = false
        val capture = QueueCapture()
        var saved: List<RemoteBook> = emptyList()
        val autoFetch = BundleAutoFetch(
            enabled = { enabled },
            enqueue = { bookId, accountKey, sha256 -> capture.queued += Queued(bookId, accountKey, sha256) },
            record = { _, queued -> capture.records += queued },
            loadCandidates = { saved },
            saveCandidates = { _, candidates -> saved = candidates },
        )
        val repo = repository(catalog, autoFetch)

        assertTrue(repo.refresh().completed)
        assertTrue("the switch is off, nothing is queued", capture.queued.isEmpty())

        // The cursor has moved past the page that named the bundle.
        catalog.changes = CatalogChanges("c2", false, emptyList(), emptyList())
        enabled = true
        assertTrue(repo.refresh().completed)

        assertEquals(listOf("bundle-1"), capture.queued.map { it.bookId })
    }

    // --- dev-2 B2: the cap's overflow survives a short-circuit page ---------

    @Test
    fun `a cap-overflow bundle on the short-circuit path is queued on the next refresh`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val one = bundle("b-1", sha = "s1", size = 1L * MB)
        val two = bundle("b-2", sha = "s2", size = 2L * MB)
        val three = bundle("b-3", sha = "s3", size = 3L * MB)
        val four = bundle("b-4", sha = "s4", size = 4L * MB)
        val catalog = CountingCatalog(
            changes = CatalogChanges("c1", false, listOf(four, three, two, one), emptyList()),
        )
        val capture = QueueCapture()
        val repo = repository(catalog, capture.autoFetch())

        repo.refresh()
        assertEquals(setOf("b-1", "b-2", "b-3"), capture.queued.map { it.bookId }.toSet())

        // The next changes page is empty: the cursor moved past the page that
        // named the fourth. It still has to be queued.
        catalog.changes = CatalogChanges("c2", false, emptyList(), emptyList())
        capture.queued.clear()
        repo.refresh()

        assertEquals(listOf("b-4"), capture.queued.map { it.bookId })
    }

    // --- dev-2: boundaries of the selection --------------------------------

    @Test
    fun `the selection allows exactly 200 MiB and stops one byte over`() {
        val exact = listOf(bundle("a", size = 100L * MB), bundle("b", size = 100L * MB))
        assertEquals(listOf("a", "b"), bundleAutoFetchSelection(exact).map { it.remoteId })
        assertTrue(bundleAutoFetchSelection(listOf(bundle("too-big", size = 200L * MB + 1))).isEmpty())
    }

    @Test
    fun `a bundle with no size sorts last and costs no budget`() {
        val sized = bundle("sized", size = 200L * MB)
        val noSize = bundle("no-size", size = null)
        assertEquals(
            listOf("sized", "no-size"),
            bundleAutoFetchSelection(listOf(noSize, sized)).map { it.remoteId },
        )
        // 200 MiB exactly is taken; the null one is charged nothing and still fits.
        assertEquals(2, bundleAutoFetchSelection(listOf(noSize, sized)).size)
    }

    @Test
    fun `equal sizes break by remoteId and zero is a size`() {
        assertEquals(
            listOf("a", "b"),
            bundleAutoFetchSelection(listOf(bundle("b", size = 0), bundle("a", size = 0))).map { it.remoteId },
        )
    }

    @Test
    fun `an enabled round that queues nothing records zero`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val capture = QueueCapture()
        repository(CountingCatalog(pages = listOf(emptyList())), capture.autoFetch()).refresh()
        assertEquals(listOf(0), capture.records)
    }

    @Test
    fun `the account is checked again before the enqueue`() = runTest {
        connect(ServerKind.LISEUR_SYNC)
        val bundle = bundle("bundle-1", sha = "aa11")
        val capture = QueueCapture()
        var first = true
        val autoFetch = BundleAutoFetch(
            enabled = {
                if (first) {
                    first = false
                    db.remoteServerDao().upsert(db.remoteServerDao().get()!!.copy(addedAt = 99L))
                }
                true
            },
            enqueue = { bookId, accountKey, sha256 -> capture.queued += Queued(bookId, accountKey, sha256) },
            record = { _, queued -> capture.records += queued },
        )
        repository(CountingCatalog(pages = listOf(listOf(bundle))), autoFetch).refresh()

        assertTrue("the account changed before the enqueue", capture.queued.isEmpty())
    }

    // --- A-7: a refresh queue and download-all share one unique work --------

    @Test
    fun `a bundle the refresh queued is still one unique work when download all queues it too`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, Configuration.Builder().setExecutor { }.build())
        }
        connect(ServerKind.LISEUR_SYNC)
        val bundle = bundle("bundle-a7", sha = "aa11", size = 1024)
        val autoFetch = BundleAutoFetch(
            enabled = { true },
            enqueue = { bookId, accountKey, sha256 ->
                com.chmouel.liseur.data.liseursync.MdBundleDownloadWorker
                    .enqueue(context, bookId, accountKey, sha256).await()
            },
        )
        repository(CountingCatalog(pages = listOf(listOf(bundle))), autoFetch).refresh()

        val workManager = WorkManager.getInstance(context)
        assertEquals(1, workManager.getWorkInfosForUniqueWork("md-bundle-${db.remoteServerDao().get()!!.accountKey}-bundle-a7").get().size)

        val store = BulkDownloadStore(context)
        val downloads = BookDownloadRepository(
            context = context,
            bookDao = db.bookDao(),
            bookRemoval = removal(),
            scope = CoroutineScope(Dispatchers.Unconfined),
            bulkStore = store,
        )
        val accepted = downloads.enqueueAll(
            accountKey = db.remoteServerDao().get()!!.accountKey,
            bundles = listOf(BulkBundle("bundle-a7", "aa11", 1024)),
        )

        assertEquals(1, workManager.getWorkInfosForUniqueWork("md-bundle-${db.remoteServerDao().get()!!.accountKey}-bundle-a7").get().size)
        val batch = store.current()
        if (batch != null) {
            val tagged = workManager.getWorkInfosByTag(BookDownloadRepository.batchTag(batch.id)).get().size
            assertEquals("the batch total is the tag count, not one short", batch.total, tagged)
        } else {
            assertEquals("nothing accepted, so no batch was left behind", 0, accepted)
        }
    }

    @Test
    fun `download all first leaves one unique work and a total equal to its tagged count`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, Configuration.Builder().setExecutor { }.build())
        }
        connect(ServerKind.LISEUR_SYNC)
        val bundle = bundle("bundle-a7b", sha = "aa11", size = 1024)
        val store = BulkDownloadStore(context)
        val downloads = BookDownloadRepository(
            context = context,
            bookDao = db.bookDao(),
            bookRemoval = removal(),
            scope = CoroutineScope(Dispatchers.Unconfined),
            bulkStore = store,
        )
        val accepted = downloads.enqueueAll(
            accountKey = db.remoteServerDao().get()!!.accountKey,
            bundles = listOf(BulkBundle("bundle-a7b", "aa11", 1024)),
        )
        val workManager = WorkManager.getInstance(context)
        val batch = store.current()!!
        val tagged = workManager.getWorkInfosByTag(BookDownloadRepository.batchTag(batch.id)).get().size
        assertEquals(1, accepted)
        assertEquals(1, tagged)
        assertEquals(batch.total, tagged)

        val autoFetch = BundleAutoFetch(
            enabled = { true },
            enqueue = { bookId, accountKey, sha256 ->
                com.chmouel.liseur.data.liseursync.MdBundleDownloadWorker
                    .enqueue(context, bookId, accountKey, sha256).await()
            },
        )
        repository(CountingCatalog(pages = listOf(listOf(bundle))), autoFetch).refresh()

        assertEquals(1, workManager.getWorkInfosForUniqueWork("md-bundle-${db.remoteServerDao().get()!!.accountKey}-bundle-a7b").get().size)
        assertEquals(batch.total, workManager.getWorkInfosByTag(BookDownloadRepository.batchTag(batch.id)).get().size)
    }

    // --- helpers -------------------------------------------------------------

    private data class Queued(val bookId: String, val accountKey: String, val sha256: String?)

    private class QueueCapture {
        val queued = mutableListOf<Queued>()
        val records = mutableListOf<Int>()
        var saved: List<RemoteBook> = emptyList()

        fun autoFetch(enabled: Boolean = true) = BundleAutoFetch(
            enabled = { enabled },
            enqueue = { bookId, accountKey, sha256 -> queued += Queued(bookId, accountKey, sha256) },
            record = { _, queued -> records += queued },
            loadCandidates = { saved },
            saveCandidates = { _, candidates -> saved = candidates },
        )
    }

    private class CountingCatalog(
        var changes: CatalogChanges? = null,
        private val pages: List<List<RemoteBook>> = emptyList(),
        private val complete: Boolean = true,
    ) : CatalogSource {
        var allBooksCalls = 0
        var changesCalls = 0

        override suspend fun changes(
            baseUrl: String,
            credentials: RemoteCredentials,
            cursor: String?,
        ): CatalogChanges? {
            changesCalls++
            return changes
        }

        override suspend fun allBooks(
            baseUrl: String,
            credentials: RemoteCredentials,
            onPage: suspend (List<RemoteBook>) -> Unit,
        ): CatalogWalk {
            allBooksCalls++
            pages.forEach { onPage(it) }
            return CatalogWalk(complete = complete)
        }

        override suspend fun search(
            baseUrl: String,
            credentials: RemoteCredentials,
            query: String,
        ): List<RemoteBook> = emptyList()
    }

    private suspend fun connect(kind: ServerKind = ServerKind.LISEUR_SYNC) {
        db.remoteServerDao().upsert(
            RemoteServer(
                kind = kind,
                baseUrl = "https://books.example",
                catalogUrl = "https://books.example",
                username = "reader",
                passwordCipher = null,
                apiKeyCipher = if (kind == ServerKind.KOMGA) RemoteServer.seal("a-key") else null,
                accountId = "u1",
                userId = null,
                koboTokenCipher = null,
                canDownload = true,
                canManageLibrary = kind == ServerKind.LISEUR_SYNC,
                addedAt = 0L,
                catalogSyncedAt = null,
                positionSyncedAt = null,
                syncToken = null,
                liseurTokenCipher = if (kind == ServerKind.LISEUR_SYNC) RemoteServer.seal("token") else null,
            ),
        )
    }

    private fun repository(
        catalog: CatalogSource,
        autoFetch: BundleAutoFetch? = null,
    ) = RemoteCatalogRepository(
        router = RemoteRouter(
            serverDao = db.remoteServerDao(),
            catalogs = mapOf(
                ServerKind.KOMGA to catalog,
                ServerKind.LISEUR_SYNC to catalog,
                ServerKind.CUSTOM to catalog,
            ),
            files = emptyMap(),
            positions = emptyMap(),
        ),
        serverDao = db.remoteServerDao(),
        bookDao = db.bookDao(),
        bookRemoval = removal(),
        metadataDao = db.bookMetadataDao(),
        identityDao = db.workIdentityDao(),
        bundleAutoFetch = autoFetch,
    )

    private fun removal() = BookRemoval(
        db.bookDao(),
        db.readingSessionDao(),
        db.syncPeerStateDao(),
        db.workIdentityDao(),
        db.readingProgressDao(),
        db.annotationDao(),
        db.annotationSyncDao(),
        bookOrbitBindings = db.bookOrbitBindingDao(),
    )

    private fun book(id: String) = RemoteBook(
        remoteId = id,
        title = id,
        author = null,
        coverHref = null,
        downloadHref = "/api/v1/books/$id/file",
        updatedAt = null,
        pageCount = null,
    )

    private fun bundle(id: String, sha: String? = null, size: Long? = null, title: String = id) =
        book(id).copy(mediaType = MdBundle.MEDIA_TYPE, sha256 = sha, sizeBytes = size, title = title)

    private suspend fun mdRow(url: String, title: String, remoteUuid: String? = null) {
        db.bookDao().upsert(
            Book(
                url = url,
                title = title,
                author = null,
                coverPath = null,
                source = MdShelfBridge.SOURCE,
                addedAt = 1,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
                remoteUuid = remoteUuid,
            ),
        )
    }

    private companion object {
        const val MB = 1024L * 1024L
    }
}
