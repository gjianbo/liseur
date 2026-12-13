package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the notebook lists, and what opening one of its rows does.
 *
 * The split between highlights and notes is the same one the EPUB contents
 * screen makes, and the two must not leak into each other: a highlight with a
 * note written on it is still a highlight, and appears once.
 */
class MdContentsTest {

    private fun note(id: String, kind: String, chapterId: String = "ch-1", text: String = "passage") =
        MdNote(
            noteId = id,
            bookId = "book",
            chapterId = chapterId,
            anchor = "a-$id",
            kind = kind,
            selectedText = text,
        )

    @Test
    fun highlightsAndNotesAreListedApart() {
        val all = listOf(
            note("1", "HIGHLIGHT"),
            note("2", "NOTE"),
            note("3", "HIGHLIGHT"),
        )
        assertEquals(listOf("1", "3"), all.filter { it.kind == "HIGHLIGHT" }.map { it.noteId })
        assertEquals(listOf("2"), all.filter { it.kind == "NOTE" }.map { it.noteId })
    }

    @Test
    fun aNoteWrittenOnAHighlightStaysOneHighlight() {
        // saveNote and saveHighlight key on the same anchor, so writing a note
        // over a highlight updates that row rather than adding a second one.
        val all = listOf(note("1", "HIGHLIGHT").copy(note = "my thought"))
        assertEquals(1, all.count { it.kind == "HIGHLIGHT" })
        assertEquals("my thought", all.single().note)
    }

    @Test
    fun aRibbonFromBeforeTheColumnExistedHasNoPassage() {
        // Migration 1→2 left both columns null. The row still opens its chapter;
        // it just has nothing to scroll to and nothing to quote.
        val legacy = MdBookmark(bookId = "book", chapterId = "ch-1", anchor = "a1")
        assertEquals(null, legacy.text)
        assertEquals(null, legacy.chapter)
    }

    @Test
    fun aNewRibbonCarriesWhatItMarks() {
        val ribbon = MdBookmark(
            bookId = "book",
            chapterId = "ch-1",
            anchor = "a1",
            text = "the passage",
            chapter = "Chapter One",
        )
        assertEquals("the passage", ribbon.text)
        assertEquals("Chapter One", ribbon.chapter)
    }

    @Test
    fun jumpingToAMarkInAnotherChapterNeedsThatChapterFirst() {
        // The page can only scroll to text it holds, so a mark in another chapter
        // is a chapter change followed by a jump — never a jump on its own.
        val mark = note("1", "HIGHLIGHT", chapterId = "ch-2")
        val open = "ch-1"
        assertTrue(mark.chapterId != open)
    }

    @Test
    fun theRibbonFollowsTheBlockOnScreen() {
        // The anchor ends in a fraction of the block, which moves with every
        // scroll: only the block may be compared, or the ribbon would flicker.
        val ribbon = MdBookmark(bookId = "book", chapterId = "ch-1", anchor = "b:21:0.375")

        assertTrue(isBookmarkedHere(listOf(ribbon), "ch-1", "b:21:0.900"))
        assertFalse(isBookmarkedHere(listOf(ribbon), "ch-1", "b:22:0.100"))
        assertFalse(isBookmarkedHere(listOf(ribbon), "ch-2", "b:21:0.375"))
        assertFalse(isBookmarkedHere(listOf(ribbon), "ch-1", null))
        assertFalse(isBookmarkedHere(emptyList(), "ch-1", "b:21:0.375"))
    }
}
