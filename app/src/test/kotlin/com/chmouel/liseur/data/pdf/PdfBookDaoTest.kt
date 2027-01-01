package com.chmouel.liseur.data.pdf

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PdfBookDaoTest {
    @Test
    fun deletionClearsPrivateStateAndLateCheckpointsCannotRestoreIt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, PdfBooksDatabase::class.java).build()
        try {
            val dao = db.pdfDao()
            val book = PdfBookEntity("abc", "test.pdf", "Test", null, 3, null, "[]", true, 1)
            dao.upsertBook(book)
            val position = PdfProgressEntity(book.bookId, 2, 0.0, 10)
            assertTrue(dao.saveIfPresent(position))
            assertFalse(dao.saveIfPresent(position.copy(page = 1, updatedAt = 9)))
            assertEquals(position, dao.progress(book.bookId))
            dao.insertBookmark(PdfBookmarkEntity(bookId = book.bookId, page = 2, offsetFraction = 0.0, title = "3", createdAt = 2))
            PdfAnnotationRepository(dao).saveNote(book.bookId, 2, emptyList(), "text", "note", 0)
            assertEquals(book, dao.removeBook(book.bookId))
            assertFalse(dao.saveIfPresent(position.copy(updatedAt = 11)))
            assertNull(dao.book(book.bookId))
            assertNull(dao.progress(book.bookId))
            assertTrue(dao.bookmarksAt(book.bookId, 2).isEmpty())
            assertTrue(dao.allAnnotations(book.bookId).isEmpty())
        } finally {
            db.close()
        }
    }
}
