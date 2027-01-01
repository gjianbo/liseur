package com.chmouel.liseur.data.pdf

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.liseursync.restorableLocator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PdfLocatorTest {
    @Test
    fun theLocatorKeepsPageCountAndOffsetOnTheWayBack() {
        val encoded = encodePdfLocator(page = 4, pageCount = 10, offsetFraction = 0.3)
        val decoded = decodePdfLocator(encoded)
        assertNotNull(decoded)
        assertEquals(4, decoded!!.page)
        assertEquals(10, decoded.pageCount)
        assertEquals(0.3, decoded.offsetFraction, 1e-9)
    }

    @Test
    fun aForeignLocatorIsNotMistakenForAPdfOne() {
        assertNull(decodePdfLocator(null))
        assertNull(decodePdfLocator("{}"))
        assertNull(decodePdfLocator("""{"href":"chapter1.xhtml","locations":{"progression":0.2}}"""))
        assertNull(decodePdfLocator("""{"format":"liseur-pdf","page":-1}"""))
    }

    @Test
    fun aPositionIsProjectedOntoTheShelfRowWithItsLocator() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        try {
            val sha = "b".repeat(64)
            library.bookDao().upsert(
                Book(
                    url = PdfShelfBridge.urlFor(sha),
                    title = "A PDF",
                    author = null,
                    coverPath = null,
                    source = PdfShelfBridge.SOURCE,
                    addedAt = 1_000,
                    lastOpenedAt = null,
                    downloadState = DownloadState.DOWNLOADED,
                ),
            )
            PdfProgressProjection.project(library, sha, page = 4, pageCount = 10, offsetFraction = 0.3, at = 5_000)
            val row = library.readingProgressDao().get(PdfShelfBridge.urlFor(sha))
            assertNotNull(row)
            assertEquals(4.0 / 9.0, row!!.totalProgression!!, 1e-9)
            assertEquals(encodePdfLocator(4, 10, 0.3), row.locatorJson)
            assertEquals(5_000L, row.readAt)
            assertEquals(1L, row.localRevision)
            assertEquals(1L, row.positionRevision)

            // A second local page turn advances both revisions so the sync
            // engine sees an unsent local move.
            PdfProgressProjection.project(library, sha, page = 6, pageCount = 10, offsetFraction = 0.0, at = 6_000)
            val moved = library.readingProgressDao().get(PdfShelfBridge.urlFor(sha))!!
            assertEquals(2L, moved.localRevision)
            assertEquals(2L, moved.positionRevision)

            // A remote position mirrored by applyPdfRemotePosition must not
            // read as a new local move.
            PdfProgressProjection.project(
                library, sha, page = 7, pageCount = 10, offsetFraction = 0.0, at = 7_000,
                onlyIfNewer = false, localWrite = false,
            )
            val mirrored = library.readingProgressDao().get(PdfShelfBridge.urlFor(sha))!!
            assertEquals(2L, mirrored.localRevision)
            assertEquals(2L, mirrored.positionRevision)
        } finally {
            library.close()
        }
    }

    @Test
    fun theReceivePathKeepsThisAppsOwnPdfLocator() {
        val locator = encodePdfLocator(3, 8, 0.12)
        assertEquals(locator, restorableLocator(locator, "sha", null, locallyAuthored = true))
    }

    @Test
    fun theReceivePathStillRefusesALocatorFromAnotherEdition() {
        val locator = encodePdfLocator(3, 8, 0.12)
        assertNull(restorableLocator(locator, "sha", null, locallyAuthored = false))
    }
}
