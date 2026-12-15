package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.markdown.MdChapter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What a search result says, and where tapping it lands.
 *
 * The `occurrence` is the part worth pinning: it is what makes the second hit in
 * a chapter open the second hit rather than the first, and it only works if this
 * counting matches the page's own `MD_FIND`.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdSearchTest {

    private fun chapter(id: String, title: String, html: String, order: Int = 0) = MdChapter(
        chapterId = id,
        bookId = "b1",
        ident = "$id.md",
        title = title,
        orderSort = order,
        markdown = "",
        html = html,
        anchor = "h:$title",
    )

    @Test
    fun `a hit names its chapter and quotes the words around it`() {
        val chapters = listOf(
            chapter("c1", "One", "<p>开头一段。这里有原来的句子，后面还有话。</p>"),
        )

        val hits = runBlocking { searchChapters(chapters, "原来的句子") }

        assertEquals(1, hits.size)
        assertEquals("c1", hits.single().chapterId)
        assertEquals("One", hits.single().chapterTitle)
        assertTrue(hits.single().snippet.contains("原来的句子"))
        assertTrue(hits.single().snippet.contains("这里有"))
    }

    @Test
    fun `each appearance in a chapter is its own hit, counted in order`() {
        val chapters = listOf(
            chapter(
                "c1", "One",
                "<p>前面有很多话，用来把两处之间的距离拉开，免得片段互相盖住。" +
                    "原来的句子。中间还隔着一整段不短的话，好让两个片段看得出不一样。" +
                    "原来的句子。最后是一些收尾的话，也同样写得长一点。</p>",
            ),
        )

        val hits = runBlocking { searchChapters(chapters, "原来的句子") }

        assertEquals(2, hits.size)
        assertEquals(listOf(0, 1), hits.map { it.occurrence })
        // Two hits, two snippets: the second must not be a copy of the first.
        assertTrue(hits[0].snippet != hits[1].snippet)
    }

    @Test
    fun `case is ignored`() {
        val chapters = listOf(chapter("c1", "One", "<p>The Anchor and the anchor</p>"))

        val hits = runBlocking { searchChapters(chapters, "ANCHOR") }

        assertEquals(2, hits.size)
    }

    @Test
    fun `chapters are searched in the order they are given`() {
        val chapters = listOf(
            chapter("c1", "One", "<p>needle</p>", order = 0),
            chapter("c2", "Two", "<p>needle</p>", order = 1),
        )

        val hits = runBlocking { searchChapters(chapters, "needle") }

        assertEquals(listOf("c1", "c2"), hits.map { it.chapterId })
        assertEquals(listOf(0, 0), hits.map { it.occurrence })
    }

    @Test
    fun `a blank query finds nothing`() {
        val chapters = listOf(chapter("c1", "One", "<p>anything</p>"))

        assertTrue(runBlocking { searchChapters(chapters, "") }.isEmpty())
        assertTrue(runBlocking { searchChapters(chapters, "   ") }.isEmpty())
    }

    @Test
    fun `the limit stops the search, not the chapter`() {
        val body = (1..20).joinToString(" ") { "hit$it" }
        val chapters = listOf(chapter("c1", "One", "<p>$body</p>"))

        val hits = runBlocking { searchChapters(chapters, "hit", limit = 5) }

        assertEquals(5, hits.size)
    }

    @Test
    fun `a snippet at the very start has no leading ellipsis`() {
        val chapters = listOf(chapter("c1", "One", "<p>needle then a lot of words follow it here</p>"))

        val snippet = runBlocking { searchChapters(chapters, "needle") }.single().snippet

        assertTrue(snippet.startsWith("needle"))
        assertTrue(snippet.endsWith("…"))
    }

    @Test
    fun `a hit that appears twice in one line keeps its own place`() {
        // The exact shape that made the EPUB reader's own search ambiguous:
        // the same words twice, one line apart.
        val chapters = listOf(
            chapter("c1", "One", "<p>重复的句子。</p><p>别的。</p><p>重复的句子。</p>"),
        )

        val hits = runBlocking { searchChapters(chapters, "重复的句子") }

        assertEquals(2, hits.size)
        assertEquals(listOf(0, 1), hits.map { it.occurrence })
    }

    @Test
    fun `an overlapping match keeps the occurrence the page counts`() {
        // Readium's search returns non-overlapping matches; MD_FIND steps one
        // character at a time. In "aaaa" the second match starts at index 2,
        // which the page calls occurrence 2 — not 1.
        val chapters = listOf(chapter("c1", "One", "<p>aaaa</p>"))

        val hits = runBlocking { searchChapters(chapters, "aa") }

        assertEquals(2, hits.size)
        assertEquals(listOf(0, 2), hits.map { it.occurrence })
    }
}
