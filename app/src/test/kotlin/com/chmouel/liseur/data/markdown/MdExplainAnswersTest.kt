package com.chmouel.liseur.data.markdown

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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

/**
 * Pins what the answer cache forgets: an answer past its window, and answers
 * past the newest of a book. A cache that grows forever is a leak with a
 * friendly name.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdExplainAnswersTest {

    private lateinit var db: MdDatabase
    private lateinit var dao: MdExplainAnswerDao

    @Before
    fun open() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
        dao = db.explainAnswers()
        // The answer table hangs off md_book: a book has to exist for its answers to.
        db.books().upsert(MdBook(bookId = "b1", title = "One", source = "ZIP", rootPath = "/tmp/b1"))
        db.books().upsert(MdBook(bookId = "b2", title = "Two", source = "ZIP", rootPath = "/tmp/b2"))
    }

    @After
    fun close() {
        db.close()
    }

    private fun row(key: String, at: Long) = MdExplainAnswer(
        bookId = "b1",
        chapterId = "c1",
        answerKey = key,
        selection = "s",
        answer = "a",
        updatedAt = at,
    )

    @Test
    fun `an answer older than the window is dropped on the next save`() = runBlocking {
        dao.save(row("old", 0))
        val answers = MdExplainAnswers(dao, now = { MdExplainAnswers.MAX_AGE_MS + 1 })
        answers.save("b1", "c1", "new", "s", "a")

        assertNull(dao.answer("b1", "c1", "old"))
        assertNotNull(dao.answer("b1", "c1", "new"))
    }

    @Test
    fun `one book keeps only its newest answers`() = runBlocking {
        for (i in 1..MdExplainAnswers.MAX_PER_BOOK) dao.save(row("k$i", i.toLong()))
        val answers = MdExplainAnswers(dao, now = { 10_000L })
        answers.save("b1", "c1", "newest", "s", "a")

        assertEquals(MdExplainAnswers.MAX_PER_BOOK, dao.count())
        assertNull(dao.answer("b1", "c1", "k1"))
        assertNotNull(dao.answer("b1", "c1", "newest"))
    }

    @Test
    fun `another book's answers are not trimmed by this one`() = runBlocking {
        dao.save(MdExplainAnswer("b2", "c1", "other", "s", "a", updatedAt = 1))
        val answers = MdExplainAnswers(dao, now = { 10_000L })
        answers.save("b1", "c1", "k", "s", "a")

        assertNotNull(dao.answer("b2", "c1", "other"))
    }
}
