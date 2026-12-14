package com.chmouel.liseur.data.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The four columns and the three rows that carry them.
 *
 * A note stores its passage once, in `selected_text`, and a ribbon stores it in
 * `text`; the anchor reads from those rather than duplicating them, so this pins
 * which column each row reads.
 */
class MdAnchorRefTest {

    @Test
    fun aRefWithWordsSaysSo() {
        assertTrue(MdAnchorRef(selector = "body > p", highlight = "passage").hasQuote)
        assertFalse(MdAnchorRef(selector = "body > p").hasQuote)
        assertFalse(MdAnchorRef().hasQuote)
    }

    @Test
    fun aRefIsBlankOnlyWhenItSaysNothing() {
        assertTrue(MdAnchorRef().isBlank)
        // A selector alone is worth keeping: it narrows the search even without
        // the words, and the reader uses it before falling back to the chapter.
        assertFalse(MdAnchorRef(selector = "body > p:nth-of-type(2)").isBlank)
        assertFalse(MdAnchorRef(highlight = "passage").isBlank)
    }

    @Test
    fun aNoteReadsItsPassageFromSelectedText() {
        val note = MdNote(
            noteId = "n1",
            bookId = "b1",
            chapterId = "c1",
            anchor = "r:10:20",
            kind = "HIGHLIGHT",
            selectedText = "the passage",
            selector = "body > p:nth-of-type(3)",
            quoteBefore = "before",
            quoteAfter = "after",
        )

        assertEquals(
            MdAnchorRef("body > p:nth-of-type(3)", "before", "the passage", "after"),
            note.anchorRef(),
        )
    }

    @Test
    fun aRibbonReadsItsPassageFromText() {
        val bookmark = MdBookmark(
            bookId = "b1",
            chapterId = "c1",
            anchor = "r:40:44",
            text = "a ribbon",
            selector = "body > p:nth-of-type(1)",
            quoteBefore = "before",
            quoteAfter = "after",
        )

        assertEquals(
            MdAnchorRef("body > p:nth-of-type(1)", "before", "a ribbon", "after"),
            bookmark.anchorRef(),
        )
    }

    @Test
    fun aPositionHasItsOwnHighlightColumn() {
        val progress = MdProgress(
            bookId = "b1",
            chapterId = "c1",
            anchor = "b:2:0.5",
            selector = "body > p:nth-of-type(7)",
            quoteBefore = "before",
            quoteHighlight = "the word",
            quoteAfter = "after",
        )

        assertEquals(
            MdAnchorRef("body > p:nth-of-type(7)", "before", "the word", "after"),
            progress.anchorRef(),
        )
    }

    @Test
    fun aRowWrittenBeforeTheColumnsReadsAsAnEmptyRef() {
        val legacy = MdNote(
            noteId = "n1",
            bookId = "b1",
            chapterId = "c1",
            anchor = "r:10:20",
            kind = "HIGHLIGHT",
            selectedText = "the passage",
        )

        val ref = legacy.anchorRef()
        assertNull(ref.selector)
        assertNull(ref.before)
        assertNull(ref.after)
        // The passage is still there, which is what `nearby` searches for.
        assertEquals("the passage", ref.highlight)
    }
}
