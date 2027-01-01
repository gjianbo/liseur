package com.chmouel.liseur.data.pdf

import android.app.Application
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.library.BookRemoval
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A PDF downloaded from a catalog replaces its catalog row with a PDF shelf row. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PdfRemoteAdoptionTest {

    private lateinit var db: LiseurDatabase
    private lateinit var removal: BookRemoval
    private val stubUrl = "liseur-sync:srv-1"
    private val sha = "a".repeat(64)
    private val pdfUrl get() = PdfShelfBridge.urlFor(sha)

    @Before
    fun open() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        removal = BookRemoval(
            bookDao = db.bookDao(),
            sessionDao = db.readingSessionDao(),
            peerStateDao = db.syncPeerStateDao(),
            identityDao = db.workIdentityDao(),
            progressDao = db.readingProgressDao(),
            annotationDao = db.annotationDao(),
            annotationSyncDao = db.annotationSyncDao(),
            inTransaction = { work -> db.withTransaction { work() } },
        )
    }

    @After
    fun close() {
        db.close()
    }

    private fun stub() = Book(
        url = stubUrl,
        title = "Server Title",
        author = "Server Author",
        coverPath = null,
        source = null,
        addedAt = 1000,
        lastOpenedAt = null,
        remoteUuid = "srv-1",
        browseServerId = 7,
        coverUrl = "/v1/books/srv-1/cover",
        downloadHref = "/v1/books/srv-1/download",
        downloadState = DownloadState.REMOTE,
        remoteUpdatedAt = 5000,
        seriesName = "A Series",
        seriesIndex = 2.0,
        catalogSeriesName = "A Series",
        catalogSeriesIndex = 2.0,
        catalogFolderId = "folder-1",
    )

    private fun entity() = PdfBookEntity(
        bookId = sha,
        filePath = "/files/pdf/books/$sha.pdf",
        title = "Server Title",
        author = "Server Author",
        pageCount = 6,
        coverPath = "/files/pdf/covers/$sha.png",
        outlineJson = "[]",
        outlineParsed = true,
        importedAt = 2000,
    )

    @Test
    fun `the catalog row becomes a PDF shelf row carrying the server identity`() = runBlocking {
        db.bookDao().upsert(stub())

        val adopted = adoptDownloadedPdf(db.bookDao(), removal, stubUrl, "srv-1", entity())

        assertEquals(pdfUrl, adopted)
        assertNull(db.bookDao().getByUrl(stubUrl))
        val row = db.bookDao().getByUrl(pdfUrl)
        assertNotNull(row)
        assertEquals("srv-1", row!!.remoteUuid)
        assertEquals(7L, row.browseServerId)
        assertEquals("Server Title", row.title)
        assertEquals("Server Author", row.author)
        assertEquals("/v1/books/srv-1/download", row.downloadHref)
        assertEquals("A Series", row.seriesName)
        assertEquals(2.0, row.seriesIndex!!, 0.0)
        assertEquals("/files/pdf/covers/$sha.png", row.coverPath)
        assertEquals(PdfShelfBridge.SOURCE, row.source)
        assertEquals(DownloadState.DOWNLOADED, row.downloadState)
        assertNull(row.localUri)
        assertEquals(1000L, row.addedAt)
    }

    @Test
    fun `an existing local PDF row keeps its identity and gains the server link`() = runBlocking {
        db.bookDao().upsert(stub())
        db.bookDao().upsert(
            Book(
                url = pdfUrl,
                title = "Local Title",
                author = null,
                coverPath = "/files/pdf/covers/local.png",
                source = PdfShelfBridge.SOURCE,
                addedAt = 500,
                lastOpenedAt = 900,
                downloadState = DownloadState.DOWNLOADED,
            ),
        )
        val localId = db.bookDao().getByUrl(pdfUrl)!!.id

        val adopted = adoptDownloadedPdf(db.bookDao(), removal, stubUrl, "srv-1", entity())

        assertEquals(pdfUrl, adopted)
        assertNull(db.bookDao().getByUrl(stubUrl))
        val rows = db.bookDao().allOnce()
        assertEquals(1, rows.size)
        val row = rows.single()
        assertEquals(localId, row.id)
        assertEquals(500L, row.addedAt)
        assertEquals(900L, row.lastOpenedAt)
        assertEquals("/files/pdf/covers/local.png", row.coverPath)
        assertEquals("srv-1", row.remoteUuid)
        assertEquals(7L, row.browseServerId)
    }

    @Test
    fun `a catalog row relinked to another server id is left alone`() = runBlocking {
        db.bookDao().upsert(stub().copy(remoteUuid = "srv-other"))

        val adopted = adoptDownloadedPdf(db.bookDao(), removal, stubUrl, "srv-1", entity())

        assertNull(adopted)
        assertNotNull(db.bookDao().getByUrl(stubUrl))
        assertNull(db.bookDao().getByUrl(pdfUrl))
    }

    @Test
    fun `nothing is created when the catalog row is gone`() = runBlocking {
        val adopted = adoptDownloadedPdf(db.bookDao(), removal, stubUrl, "srv-1", entity())

        assertNull(adopted)
        assertNull(db.bookDao().getByUrl(pdfUrl))
    }
}
