package com.chmouel.liseur.data.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shape of an exported notebook.
 *
 * The point of exporting at all is that the text lands in a note-taking app
 * readably: passages quoted, the reader's own words under them, one heading per
 * chapter in reading order. This pins the parts of that a reader would notice.
 */
class MdNotebookTest {

    private fun chapter(id: String, title: String, order: Int) = MdChapter(
        chapterId = id,
        bookId = "b1",
        ident = "$id.md",
        title = title,
        orderSort = order,
        markdown = "",
        html = "",
        anchor = "h:$title",
    )

    private fun note(
        id: String,
        chapterId: String,
        chapterTitle: String,
        passage: String,
        body: String? = null,
        kind: String = "HIGHLIGHT",
        at: Long = 1000,
    ) = MdNote(
        noteId = id,
        bookId = "b1",
        chapterId = chapterId,
        anchor = "r:1:2",
        kind = kind,
        selectedText = passage,
        note = body,
        chapter = chapterTitle,
        createdAt = at,
    )

    private val chapters = listOf(
        chapter("c1", "One", 0),
        chapter("c2", "Two", 1),
    )

    @Test
    fun `a book with no marks exports its title alone`() {
        val text = exportMdNotebookMarkdown("A book", null, chapters, emptyList(), emptyList())

        assertEquals("# A book\n", text)
    }

    @Test
    fun `the author is an italic line under the title`() {
        val text = exportMdNotebookMarkdown("A book", "Someone", chapters, emptyList(), emptyList())

        assertTrue(text.contains("*Someone*"))
    }

    @Test
    fun `a passage is quoted and a note is plain under it`() {
        val text = exportMdNotebookMarkdown(
            "A book", null, chapters,
            listOf(note("n1", "c1", "One", "the passage", "my thought")),
            emptyList(),
        )

        assertTrue(text.contains("## One"))
        assertTrue(text.contains("> the passage"))
        assertTrue(text.contains("my thought"))
    }

    @Test
    fun `a bookmark is a line, not a quote`() {
        val text = exportMdNotebookMarkdown(
            "A book", null, chapters, emptyList(),
            listOf(
                MdBookmark(bookId = "b1", chapterId = "c1", anchor = "r:5:6", text = "where I stopped", chapter = "One"),
            ),
        )

        assertTrue(text.contains("- Bookmark"))
        assertFalse(text.contains("> where I stopped"))
    }

    @Test
    fun `chapters come in reading order, not in the order they were marked`() {
        val text = exportMdNotebookMarkdown(
            "A book", null, chapters,
            listOf(
                note("n2", "c2", "Two", "later chapter", at = 1000),
                note("n1", "c1", "One", "earlier chapter", at = 5000),
            ),
            emptyList(),
        )

        assertTrue(text.indexOf("## One") < text.indexOf("## Two"))
    }

    @Test
    fun `a mark whose chapter is gone still exports, after the ones that are not`() {
        val text = exportMdNotebookMarkdown(
            "A book", null, chapters,
            listOf(
                note("n2", "gone", "Lost", "orphan"),
                note("n1", "c1", "One", "kept"),
            ),
            emptyList(),
        )

        assertTrue(text.contains("## Lost"))
        assertTrue(text.indexOf("## One") < text.indexOf("## Lost"))
    }

    @Test
    fun `a heading written in a note does not become a chapter heading`() {
        val text = exportMdNotebookMarkdown(
            "A book", null, chapters,
            listOf(note("n1", "c1", "One", "passage", "# my own heading")),
            emptyList(),
        )

        // Demoted by two levels, so it reads as part of the note rather than as
        // the next chapter.
        assertTrue(text.contains("### my own heading"))
        assertFalse(text.contains("\n## my own heading"))
    }

    @Test
    fun `two marks in one chapter keep the order they were made in`() {
        val text = exportMdNotebookMarkdown(
            "A book", null, chapters,
            listOf(
                note("n2", "c1", "One", "second", at = 2000),
                note("n1", "c1", "One", "first", at = 1000),
            ),
            emptyList(),
        )

        assertTrue(text.indexOf("> first") < text.indexOf("> second"))
    }
}
