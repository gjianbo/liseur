package com.chmouel.liseur.data.liseursync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdLocatorCodec
import com.chmouel.liseur.data.markdown.MdProgress
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Sending this device's place out.
 *
 * The property that matters is the one the server's idempotency rests on: the
 * same stored position must produce the same op, byte for byte, so a push
 * interrupted by a dead network can simply be repeated. That only holds if
 * nothing in the op comes from the clock or from a fresh read of the book.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdPositionPushTest {

    private lateinit var md: MdDatabase
    private val bookId = "b1"

    @Before
    fun open() = runBlocking {
        md = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MdDatabase::class.java,
        ).build()
        md.books().upsert(
            MdBook(bookId, "A book", "", "ZIP", rootPath = "/tmp/b1", chapterCount = 4),
        )
        md.chapters().upsertAll(
            (0 until 4).map { index ->
                MdChapter("c_$index", bookId, orderSort = index, ident = "ch$index.md",
                    title = "Ch $index", markdown = "", html = "", anchor = "a$index")
            },
        )
    }

    @After
    fun close() = md.close()

    private suspend fun storePosition(
        chapter: Int = 1,
        anchor: String = "b:7:0.1",
        updatedAt: Long = 3_000,
        highlight: String = "the words",
    ) {
        md.progress().upsert(
            MdProgress(
                bookId = bookId,
                chapterId = "c_$chapter",
                anchor = anchor,
                updatedAt = updatedAt,
                selector = "p:nth-child(4)",
                quoteBefore = "前",
                quoteHighlight = highlight,
                quoteAfter = "後",
                chapterFraction = 0.5,
            ),
        )
    }

    private suspend fun op() = MdPositionPush.op(
        md = md,
        bookId = bookId,
        workId = "work-a",
        editionSha = "sha-of-the-bundle",
        deviceKey = "phone-a",
    )

    @Test
    fun `the op carries where the reader is, in words another device can use`() = runBlocking {
        storePosition()

        val op = op()!!

        assertEquals("work-a", op.workId)
        assertEquals("sha-of-the-bundle", op.editionSha)
        assertEquals(3_000L, op.clientTs)
        // (chapter index 1 + 0.5) / 4 chapters
        assertEquals(0.375, op.progression, 1e-9)
        val locator = MdLocatorCodec.decode(op.locatorJson)!!
        assertEquals("ch1.md", locator.path)
        assertEquals("b:7:0.1", locator.anchor)
        assertEquals(0.5, locator.chapterFraction, 1e-9)
        assertEquals("the words", locator.quote?.highlight)
    }

    @Test
    fun `the same stored position sends the same op twice`() = runBlocking {
        storePosition()

        val first = op()!!
        val second = op()!!

        // The whole payload, not just the id: the server compares the payload
        // behind the id, and a field that came from the clock would make the
        // retry a conflict instead of a duplicate.
        assertEquals(first.opId, second.opId)
        assertEquals(SyncOps.toJson(first).toString(), SyncOps.toJson(second).toString())
    }

    @Test
    fun `a newer position names itself differently`() = runBlocking {
        storePosition(updatedAt = 3_000)
        val first = op()!!
        storePosition(anchor = "b:9:0.1", updatedAt = 4_000)

        assertNotEquals(first.opId, op()!!.opId)
    }

    @Test
    fun `two devices at the same revision do not silence each other`() = runBlocking {
        storePosition()

        val mine = op()!!
        val theirs = MdPositionPush.op(md, bookId, "work-a", null, deviceKey = "phone-b")!!

        assertNotEquals(mine.opId, theirs.opId)
    }

    @Test
    fun `no stored position means nothing to send`() = runBlocking {
        assertNull(op())
    }

    @Test
    fun `a chapter that is gone means nothing to send`() = runBlocking {
        storePosition(chapter = 1)
        md.chapters().deleteBook(bookId)

        // A fraction with no chapter behind it would be a guess about a book
        // this device cannot describe, and the server would keep the guess.
        assertNull(op())
    }

    @Test
    fun `a position at the top of a chapter still sends its chapter`() = runBlocking {
        md.progress().upsert(MdProgress(bookId, "c_2", anchor = null, updatedAt = 3_000))

        val locator = MdLocatorCodec.decode(op()!!.locatorJson)!!

        assertEquals("ch2.md", locator.path)
        assertNull(locator.anchor)
        assertEquals(0.0, locator.chapterFraction, 1e-9)
    }

    @Test
    fun `a huge quote is shrunk rather than dropped`() = runBlocking {
        storePosition(highlight = "字".repeat(8_000))

        val op = op()!!

        val bytes = op.locatorJson!!.toByteArray(Charsets.UTF_8).size
        assertTrue("the locator must fit the server's limit, was $bytes", bytes <= 16 * 1024)
        // And the sender agrees: the two limits are separate constants, and if
        // one moved the other would silently drop the locator instead of
        // shrinking it.
        assertNotNull("SyncOps would have dropped it", SyncOps.locatorFor(op.locatorJson))
        val locator = MdLocatorCodec.decode(op.locatorJson)!!
        assertEquals("ch1.md", locator.path)
        assertTrue((locator.quote?.highlight ?: "").isNotEmpty())
    }

    @Test
    fun `the json sent is the op the server reads back`() = runBlocking {
        storePosition()

        val json = SyncOps.toJson(op()!!)

        val readBack = SyncOps.fromJson(JSONObject(json.toString()))!!
        assertEquals("work-a", readBack.workId)
        assertEquals(0.375, readBack.progression, 1e-9)
        assertTrue(readBack.locatorJson!!.contains("\"path\":\"ch1.md\""))
    }
}
