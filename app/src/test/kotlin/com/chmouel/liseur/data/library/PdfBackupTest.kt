package com.chmouel.liseur.data.library

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.ReadingProgress
import com.chmouel.liseur.data.pdf.PdfAnnotationColors
import com.chmouel.liseur.data.pdf.PdfAnnotationRepository
import com.chmouel.liseur.data.pdf.PdfBackupPositions
import com.chmouel.liseur.data.pdf.PdfBookEntity
import com.chmouel.liseur.data.pdf.PdfBookmarkEntity
import com.chmouel.liseur.data.pdf.PdfBooksDatabase
import com.chmouel.liseur.data.pdf.PdfShelfBridge
import com.chmouel.liseur.data.pdf.decodePdfLocator
import com.chmouel.liseur.data.pdf.encodePdfLocator
import com.chmouel.liseur.data.pdf.pdfProgression
import com.chmouel.liseur.domain.BackupContents
import com.chmouel.liseur.domain.BackedUpReadingPosition
import com.chmouel.liseur.domain.decodeAnnotationBackup
import com.chmouel.liseur.domain.decodeReadingPositionBackup
import com.chmouel.liseur.domain.encodeAnnotationBackup
import java.io.File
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

@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class PdfBackupTest {
    private lateinit var context: Context
    private lateinit var library: LiseurDatabase
    private lateinit var pdf: PdfBooksDatabase
    private val sha = "b".repeat(64)
    private val url get() = PdfShelfBridge.urlFor(sha)
    private val requested = mutableListOf<String>()

    @Before
    fun open() {
        context = ApplicationProvider.getApplicationContext()
        library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        pdf = Room.inMemoryDatabaseBuilder(context, PdfBooksDatabase::class.java).build()
    }

    @After
    fun close() {
        library.close()
        pdf.close()
    }

    private fun repository(): AnnotationBackupRepository =
        AnnotationBackupRepository(context, library.annotationDao(), library.bookDao()) { requested += it }.apply {
            this.pdf = this@PdfBackupTest.pdf
        }

    private suspend fun seedBook() {
        library.bookDao().upsert(
            Book(
                url = url,
                title = "A PDF",
                author = "An author",
                coverPath = null,
                source = PdfShelfBridge.SOURCE,
                addedAt = 1_000,
                lastOpenedAt = null,
            ),
        )
        pdf.pdfDao().upsertBook(PdfBookEntity(sha, "/tmp/x.pdf", "A PDF", "An author", 10, null, "[]", true, 1_000))
    }

    private suspend fun seedMarks() {
        val marks = PdfAnnotationRepository(pdf.pdfDao())
        marks.saveHighlight(sha, 2, listOf(floatArrayOf(0.1f, 0.2f, 0.5f, 0.25f)), "a passage", PdfAnnotationColors.YELLOW, 2_000)
        marks.saveNote(sha, 3, listOf(floatArrayOf(0.15f, 0.3f, 0.6f, 0.35f)), "another passage", "my note", PdfAnnotationColors.GREEN, 3_000)
        pdf.pdfDao().insertBookmark(PdfBookmarkEntity(bookId = sha, page = 5, offsetFraction = 0.25, title = "6", createdAt = 4_000))
    }

    @Test
    fun `pdf marks travel in the annotation backup and land again`() = runTest {
        seedBook()
        seedMarks()

        val exported = repository().exportContents()
        val pdfBook = exported.books.single { PdfShelfBridge.isPdfUrl(it.bookId) }
        assertEquals(3, pdfBook.annotations.size)

        // The shared decoder still accepts every PDF mark's locator.
        val decoded = decodeAnnotationBackup(encodeAnnotationBackup(exported.books))
        assertTrue(decoded is BackupContents.Readable)
        val roundTrip = (decoded as BackupContents.Readable).books.single { it.bookId == url }
        assertEquals(3, roundTrip.annotations.size)

        val dao = pdf.pdfDao()
        dao.allAnnotations(sha).forEach { dao.deleteAnnotation(it.id) }
        dao.allBookmarks(sha).forEach { dao.deleteBookmark(it.id) }

        val imported = repository().importContents(BackupContents.Readable(listOf(roundTrip)))
        assertEquals(BackupResult.Imported(added = 3, alreadyHere = 0, skipped = 0), imported)
        assertEquals(listOf(url), requested)
        assertEquals(2, dao.allAnnotations(sha).size)
        assertEquals(1, dao.allBookmarks(sha).size)

        val highlight = dao.allAnnotations(sha).first { it.page == 2 }
        assertEquals("HIGHLIGHT", highlight.kind)
        assertEquals("a passage", highlight.selectedText)
        assertEquals(PdfAnnotationColors.YELLOW, highlight.color)
        val note = dao.allAnnotations(sha).first { it.page == 3 }
        assertEquals("NOTE", note.kind)
        assertEquals("my note", note.note)
        assertEquals(PdfAnnotationColors.GREEN, note.color)
        val bookmark = dao.allBookmarks(sha).single()
        assertEquals(5, bookmark.page)
        assertEquals(0.25, bookmark.offsetFraction, 1e-6)

        // Restoring the same backup again changes nothing.
        requested.clear()
        val again = repository().importContents(BackupContents.Readable(listOf(roundTrip)))
        assertEquals(BackupResult.Imported(added = 0, alreadyHere = 3, skipped = 0), again)
        assertTrue(requested.isEmpty())
    }

    @Test
    fun `pdf marks are skipped when the same pdf is not on the device`() = runTest {
        seedBook()
        seedMarks()
        val exported = decodeAnnotationBackup(encodeAnnotationBackup(repository().exportContents().books)) as BackupContents.Readable
        val other = exported.books.single { it.bookId == url }.copy(bookId = PdfShelfBridge.urlFor("c".repeat(64)))

        val imported = repository().importContents(BackupContents.Readable(listOf(other)))
        assertEquals(BackupResult.Imported(added = 0, alreadyHere = 0, skipped = 3), imported)
        assertTrue(requested.isEmpty())
    }

    @Test
    fun `preview counts placeable pdf marks only for a pdf already here`() = runTest {
        seedBook()
        seedMarks()
        val exported = decodeAnnotationBackup(encodeAnnotationBackup(repository().exportContents().books)) as BackupContents.Readable
        val before = repository().previewContents(exported)
        assertEquals(1, before.matchedBooks)
        assertEquals(3, before.matchedMarks)

        val other = BackupContents.Readable(exported.books.map { it.copy(bookId = PdfShelfBridge.urlFor("c".repeat(64))) })
        val missing = repository().previewContents(other)
        assertEquals(0, missing.matchedBooks)
        assertEquals(0, missing.matchedMarks)
    }

    @Test
    fun `a pdf position travels as a readium-shaped locator and restores the exact page`() = runTest {
        seedBook()
        val stored = encodePdfLocator(page = 4, pageCount = 10, offsetFraction = 0.3)
        library.readingProgressDao().upsert(
            ReadingProgress(url, stored, pdfProgression(4, 10), updatedAt = 500, readAt = 500),
        )
        val file = File.createTempFile("position-test-", ".json", context.cacheDir)
        try {
            ReadingPositionBackupRepository(
                library.readingProgressDao(),
                library.bookDao(),
                inTransaction = { work -> library.withTransaction { work() } },
            ).writeContents(file, 4096)

            val decoded = decodeReadingPositionBackup(file.readText())
            val position = decoded.single()
            assertEquals(url, position.bookId)
            assertNotNull("the backup carries the PDF locator", position.locatorJson)
            assertEquals(4, PdfBackupPositions.decode(position.locatorJson)?.page)

            val handedToPdf = mutableListOf<String>()
            ReadingPositionBackupRepository(
                library.readingProgressDao(),
                library.bookDao(),
                inTransaction = { work -> library.withTransaction { work() } },
                pdfPosition = { _, locatorJson, _, _ -> handedToPdf += locatorJson },
            ).restore(decoded)
            assertEquals(listOf(stored), handedToPdf)
            assertEquals(stored, library.readingProgressDao().get(url)?.locatorJson)
            assertEquals(4, decodePdfLocator(library.readingProgressDao().get(url)?.locatorJson)?.page)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a legacy pdf position with only a fraction still hands the progression to the pdf reader`() = runTest {
        seedBook()
        val handed = mutableListOf<Triple<String, Double?, String>>()
        ReadingPositionBackupRepository(
            library.readingProgressDao(),
            library.bookDao(),
            inTransaction = { work -> library.withTransaction { work() } },
            pdfPosition = { bookUrl, locatorJson, progression, _ -> handed += Triple(bookUrl, progression, locatorJson) },
        ).restore(listOf(BackedUpReadingPosition(url, "A PDF", "An author", "{}", 0.4, 600)))
        assertEquals(1, handed.size)
        assertEquals(url, handed.single().first)
        assertEquals(0.4, handed.single().second!!, 1e-6)
        assertEquals("{}", handed.single().third)
    }
}
