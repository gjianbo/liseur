package com.chmouel.liseur.companion

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins what a Markdown book offers the companion: the chapters before the place
 * asked from, and only those — a lookup reads what the reader has read.
 */
class MarkdownCatalogTest {

    private fun chapter(id: String, title: String, vararg blocks: String) =
        MarkdownChapter(id, title, blocks.joinToString("") { "<p>$it</p>" })

    private val book = listOf(
        chapter("ch-1", "One", "The first thing.", "The second thing."),
        chapter("ch-2", "Two", "A thing about Ada."),
        chapter("ch-3", "Three", "A thing about Grace."),
    )

    private fun catalog(vararg chapters: MarkdownChapter) = MarkdownCatalog(chapters.toList())

    @Test
    fun everyChapterIsAChapter() = runBlocking {
        val catalog = catalog(*book.toTypedArray())

        assertEquals(3, catalog.map.chapterCount)
        assertEquals("Two", catalog.map.titleOf(1))
    }

    @Test
    fun aLookupMayReadTheChaptersBeforeItAndNoFurther() = runBlocking {
        val catalog = catalog(*book.toTypedArray())
        val scope = catalog.scopeOf(MdPlace(chapter = 1, block = 0), translated = false)

        assertEquals(1, scope?.lo)
        val text = catalog.passagesBefore(scope!!).map { it.text }
        assertTrue(text.contains("The first thing."))
        // The chapter being read is not read back to the reader, and neither is
        // anything after it: that is the whole point of the scope.
        assertTrue(text.none { it.contains("Ada") })
        assertTrue(text.none { it.contains("Grace") })
    }

    @Test
    fun theFirstChapterHasNothingBeforeIt() = runBlocking {
        val catalog = catalog(*book.toTypedArray())
        val scope = catalog.scopeOf(MdPlace(chapter = 0, block = 0), translated = false)

        assertEquals(0, scope?.lo)
        assertTrue(catalog.passagesBefore(scope!!).isEmpty())
    }

    @Test
    fun aChapterIsAvailableForItsOwnRecap() = runBlocking {
        val catalog = catalog(*book.toTypedArray())

        val text = catalog.passagesOf(2).map { it.text }
        assertEquals(listOf("A thing about Grace."), text)
        // A place in the book it came from, so a recap can be opened from it.
        assertEquals(MdPlace(chapter = 2, block = 0), catalog.passagesOf(2).single().place)
    }

    @Test
    fun aBlockLongerThanOnePassageIsCutInOrder() = runBlocking {
        val long = (1..400).joinToString(" ") { "word$it" }
        val catalog = catalog(chapter("ch-1", "One", long))

        val refs = catalog.passagesOf(0).map { it.ref }
        assertTrue(refs.size > 1)
        assertEquals(refs.sorted(), refs)
    }

    @Test
    fun aBookOfOneChapterIsNotASpecialCase() = runBlocking {
        val catalog = catalog(chapter("only", "Only", "Something."))
        val scope = catalog.scopeOf(MdPlace(chapter = 0, block = 0), translated = false)

        assertEquals(1, catalog.map.chapterCount)
        assertTrue(catalog.passagesBefore(scope!!).isEmpty())
        assertEquals(listOf("Something."), catalog.passagesOf(0).map { it.text })
    }

    @Test
    fun aPlaceOutsideTheBookAsksNothing() = runBlocking {
        assertNull(catalog(*book.toTypedArray()).scopeOf(MdPlace(chapter = 9, block = 0), translated = false))
        assertTrue(catalog(*book.toTypedArray()).passagesOf(9).isEmpty())
    }

    @Test
    fun aListItemThatWrapsAParagraphIsSentOnce() = runBlocking {
        // A "loose" list writes <li><p>text</p></li>; both tags match, and taking
        // each would send every item twice and pay for it twice.
        val html = "<ul><li><p>One.</p></li><li>Two.</li></ul>"
        val catalog = catalog(MarkdownChapter("ch-1", "One", html))

        assertEquals(listOf("One.", "Two."), catalog.passagesOf(0).map { it.text })
    }

    @Test
    fun aQuotedParagraphIsSentOnce() = runBlocking {
        val html = "<blockquote><p>Quoted.</p></blockquote>"
        val catalog = catalog(MarkdownChapter("ch-1", "One", html))

        assertEquals(listOf("Quoted."), catalog.passagesOf(0).map { it.text })
    }

    @Test
    fun codeIsLeftOutOfTheCorpus() = runBlocking {
        val html = "<p>A sentence.</p><pre><code>val x = 1</code></pre>"
        val catalog = catalog(MarkdownChapter("ch-1", "One", html))

        assertEquals(listOf("A sentence."), catalog.passagesOf(0).map { it.text })
    }
}
