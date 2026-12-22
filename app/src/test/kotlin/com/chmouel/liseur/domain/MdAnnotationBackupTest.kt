package com.chmouel.liseur.domain

import com.chmouel.liseur.data.db.BookAnnotation
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdShelfBridge
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A Markdown mark's trip through a backup file.
 *
 * The file has one shape for both readers, so a Markdown mark has to be written
 * as a `BookAnnotation` and read back as one. What matters is that nothing is
 * lost on the way out — the chapter it belongs to, the offset the reader tries
 * first, and the words it falls back to — and that anything that cannot be
 * placed is dropped rather than filed somewhere wrong.
 *
 * Robolectric for `Url`, as in `MdAnchorSpikeTest`.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdAnnotationBackupTest {

    private val note = MdNote(
        noteId = "n1",
        bookId = "b1",
        chapterId = "c1",
        anchor = "r:135:136",
        kind = "NOTE",
        selectedText = "原来的句子",
        note = "a thought",
        tint = "YELLOW",
        chapter = "第一章",
        createdAt = 1_700_000_000_000,
        updatedAt = 1_700_000_001_000,
        selector = "body > p:nth-of-type(3)",
        quoteBefore = "before it",
        quoteAfter = "after it",
        wireId = "md1-0123456789abcdef0123456789abcdef",
        chapterPath = "chapters/01.md",
    )

    private val ribbon = MdBookmark(
        bookId = "b1",
        chapterId = "c1",
        anchor = "b:2:0.5",
        createdAt = 1_700_000_002_000,
        text = "where I stopped",
        chapter = "第一章",
        selector = "body > p:nth-of-type(7)",
        quoteBefore = "before",
        quoteAfter = "after",
        wireId = "md1-fedcba9876543210fedcba9876543210",
        bookmarkId = "b_0123456789abcdef",
    )

    @Test
    fun aNoteComesBackWithEverythingItWentOutWith() {
        val roundTripped = requireNotNull(note.toBackupAnnotation().toMdNote())

        assertEquals(note.bookId, roundTripped.bookId)
        assertEquals(note.chapterId, roundTripped.chapterId)
        assertEquals(note.anchor, roundTripped.anchor)
        assertEquals(note.kind, roundTripped.kind)
        assertEquals(note.selectedText, roundTripped.selectedText)
        assertEquals(note.note, roundTripped.note)
        assertEquals(note.tint, roundTripped.tint)
        assertEquals(note.chapter, roundTripped.chapter)
        assertEquals(note.createdAt, roundTripped.createdAt)
        assertEquals(note.selector, roundTripped.selector)
        assertEquals(note.quoteBefore, roundTripped.quoteBefore)
        assertEquals(note.quoteAfter, roundTripped.quoteAfter)
        assertEquals(note.wireId, roundTripped.wireId)
        assertEquals(note.wireId, roundTripped.noteId)
    }

    @Test
    fun aRibbonComesBackAsARibbon() {
        val roundTripped = requireNotNull(ribbon.toBackupAnnotation().toMdBookmark())

        assertEquals(ribbon.bookId, roundTripped.bookId)
        assertEquals(ribbon.chapterId, roundTripped.chapterId)
        assertEquals(ribbon.anchor, roundTripped.anchor)
        assertEquals(ribbon.text, roundTripped.text)
        assertEquals(ribbon.chapter, roundTripped.chapter)
        assertEquals(ribbon.selector, roundTripped.selector)
        assertEquals(ribbon.wireId, roundTripped.wireId)
        assertEquals(ribbon.wireId, roundTripped.bookmarkId)
    }

    @Test
    fun theBackupEntryNamesTheBookTheShelfDoes() {
        // `md:` is what the shelf row is keyed by, so the backup has to use the
        // same string or the import cannot tell the two apart.
        assertEquals(MdShelfBridge.urlFor("b1"), note.toBackupAnnotation().bookId)
        assertTrue(MdShelfBridge.isMarkdownUrl(note.toBackupAnnotation().bookId))
    }

    @Test
    fun theLocatorCarriesTheChapterAndTheOffset() {
        val json = JSONObject(note.toBackupAnnotation().locatorJson)
        val locator = requireNotNull(Locator.fromJSON(json))

        assertEquals("c1", locator.locations.otherLocations["mdChapter"])
        assertEquals("r:135:136", locator.locations.otherLocations["mdAnchor"])
        // And the words, in the shape the EPUB reader reads them in.
        assertEquals("原来的句子", locator.text.highlight)
    }

    @Test
    fun aMarkMadeBeforeTheAnchorsStillTravels() {
        val legacy = note.copy(selector = null, quoteBefore = null, quoteAfter = null)
        val roundTripped = requireNotNull(legacy.toBackupAnnotation().toMdNote())

        assertEquals(legacy.anchor, roundTripped.anchor)
        assertNull(roundTripped.selector)
        assertNull(roundTripped.quoteBefore)
    }

    @Test
    fun aNoteWithoutAChapterIsDroppedRatherThanFiledSomewhereWrong() {
        // Something that is not a Markdown locator: no chapter to put it in.
        val foreign = BookAnnotation(
            id = "x",
            bookId = MdShelfBridge.urlFor("b1"),
            kind = "NOTE",
            locatorJson = """{"href":"/md/b1/c1","type":"text/html"}""",
            text = "passage",
            createdAt = 1000,
        )

        assertNull(foreign.toMdNote())
        assertNull(foreign.toMdBookmark())
    }

    @Test
    fun anEpubMarkIsNotTurnedIntoAMarkdownOne() {
        val epub = BookAnnotation(
            id = "x",
            bookId = "file:///one.epub",
            kind = "NOTE",
            locatorJson = """{"href":"/ch1.xhtml","type":"application/xhtml+xml"}""",
            text = "passage",
            createdAt = 1000,
        )

        assertNull(epub.toMdNote())
    }

    @Test
    fun theTimestampIsConvertedBetweenTheTwoUnits() {
        val out = note.toBackupAnnotation()
        // md_note keeps milliseconds, the backup speaks microseconds.
        assertEquals(note.updatedAt * 1000, out.updatedAt)
        assertEquals(note.updatedAt, requireNotNull(out.toMdNote()).updatedAt)
    }

    @Test
    fun aRibbonGetsAnIdThatIsTheSameEveryTime() {
        val first = ribbon.toBackupAnnotation().id
        val second = ribbon.toBackupAnnotation().id

        assertEquals(first, second)
        assertNotNull(first)
        assertEquals(ribbon.wireId, first)
    }

    @Test
    fun aNoteTravelsUnderItsWireId() {
        assertEquals(note.wireId, note.toBackupAnnotation().id)
    }

    @Test
    fun aLegacyLocalKeyTravelsAsItselfAndComesBackWithoutAWireId() {
        // A row from before v8 (or before its first sync) has no wire id; its
        // local key is the only id the old file has, and the restore path is
        // what recognises that shape and assigns one.
        val legacyNote = note.copy(noteId = "n_old", wireId = null)
        val legacyRibbon = ribbon.copy(bookmarkId = "b_old", wireId = null)

        assertEquals("n_old", legacyNote.toBackupAnnotation().id)
        val restoredNote = requireNotNull(legacyNote.toBackupAnnotation().toMdNote())
        assertEquals("n_old", restoredNote.noteId)
        assertNull(restoredNote.wireId)

        assertEquals("b_old", legacyRibbon.toBackupAnnotation().id)
        val restoredRibbon = requireNotNull(legacyRibbon.toBackupAnnotation().toMdBookmark())
        assertEquals("b_old", restoredRibbon.bookmarkId)
        assertNull(restoredRibbon.wireId)
    }

    @Test
    fun aBackupWrittenBeforeTheEditStampFallsBackToCreationTime() {
        // The EPUB side of a restore has always done this; a Markdown mark
        // landing with updated_at = 0 would sort below everything else.
        val stamped = note.toBackupAnnotation().copy(updatedAt = 0)
        val roundTripped = requireNotNull(stamped.toMdNote())

        assertEquals(note.createdAt, roundTripped.updatedAt)
    }
}
