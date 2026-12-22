package com.chmouel.liseur.data.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdAnnotationRepository
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdWireId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * Backups carry Markdown annotations by their wire id, and restoring a backup
 * from before that still gives every mark a wire id — minted on this device —
 * so it uploads once as a new annotation instead of colliding with a key that
 * is not a protocol identity.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdAnnotationBackupWireIdTest {

    private lateinit var context: Context
    private lateinit var library: LiseurDatabase
    private lateinit var md: MdDatabase

    @Before
    fun open() {
        context = ApplicationProvider.getApplicationContext()
        library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
    }

    @After
    fun close() {
        library.close()
        md.close()
    }

    private fun repository(key: String? = null, account: String? = null) =
        AnnotationBackupRepository(context, library.annotationDao(), library.bookDao()).apply {
            markdown = md
            deviceKey = key?.let { k -> { k } }
            currentAccount = account?.let { a -> { a } }
        }

    private suspend fun seedBook() {
        md.books().upsert(
            MdBook(bookId = "b1", title = "A book", author = "Someone", source = "ZIP", rootPath = "/tmp"),
        )
        md.chapters().insertAll(
            listOf(
                MdChapter(
                    chapterId = "c1", bookId = "b1", orderSort = 0, ident = "intro.md", title = "Intro",
                    level = 0, markdown = "# Intro", html = "<h1>Intro</h1>", anchor = "c1",
                ),
            ),
        )
    }

    private suspend fun newMarkdownMarks() {
        val annotations = MdAnnotationRepository(md, deviceKey = { "device-a" }, now = { 1_000L })
        annotations.saveHighlight("b1", "c1", "Intro", "the passage", "YELLOW", "r:1:2")
        annotations.toggleBookmark("b1", "c1", "Intro", "a ribbon", "b:3:0.4")
    }

    @Test
    fun `a backup carries wire ids and restoring it brings the same identities back`() = runBlocking {
        seedBook()
        newMarkdownMarks()
        val note = md.notes().list("b1").single()
        val bookmark = md.bookmarks().list("b1").single()
        assertTrue(note.wireId!!.startsWith("md1-"))
        assertTrue(bookmark.wireId!!.startsWith("md1-"))
        assertNotEquals(note.noteId, note.wireId)
        assertNotEquals(bookmark.bookmarkId, bookmark.wireId)

        val contents = repository("device-a").exportContents()
        val backedUp = contents.books.single { MdShelfBridge.isMarkdownUrl(it.bookId) }
        assertEquals(setOf(note.wireId, bookmark.wireId), backedUp.annotations.map { it.id }.toSet())

        md.notes().delete(note.noteId)
        md.bookmarks().deleteById(bookmark.bookmarkId)
        assertTrue(md.notes().list("b1").isEmpty())
        assertTrue(md.bookmarks().list("b1").isEmpty())

        val restored = repository("device-a").importContents(contents)
        assertEquals(BackupResult.Imported(added = 2, alreadyHere = 0), restored)

        val restoredNote = md.notes().list("b1").single()
        assertEquals(note.wireId, restoredNote.wireId)
        assertEquals("a restored note is keyed by its wire id", note.wireId, restoredNote.noteId)
        assertEquals("HIGHLIGHT", restoredNote.kind)
        assertEquals("the passage", restoredNote.selectedText)
        assertEquals("YELLOW", restoredNote.tint)
        assertEquals("intro.md", restoredNote.chapterPath)

        val restoredBookmark = md.bookmarks().list("b1").single()
        assertEquals(bookmark.wireId, restoredBookmark.wireId)
        assertEquals("a restored ribbon is keyed by its wire id", bookmark.wireId, restoredBookmark.bookmarkId)
        assertEquals("b:3:0.4", restoredBookmark.anchor)
        assertEquals("a ribbon", restoredBookmark.text)
        assertEquals("intro.md", restoredBookmark.chapterPath)

        // The same file a second time is already there, by those same keys.
        val again = repository("device-a").importContents(contents)
        assertEquals(BackupResult.Imported(added = 0, alreadyHere = 2), again)
        assertEquals(1, md.notes().list("b1").size)
        assertEquals(1, md.bookmarks().list("b1").size)
        assertEquals(note.wireId, md.notes().list("b1").single().wireId)
        assertEquals(bookmark.wireId, md.bookmarks().list("b1").single().wireId)
    }

    @Test
    fun `a legacy backup with local keys restores rows that get a new wire id once`() = runBlocking {
        seedBook()
        md.notes().upsert(
            MdNote(
                noteId = "n_legacy", bookId = "b1", chapterId = "c1", anchor = "r:1:2", kind = "NOTE",
                selectedText = "the passage", note = "a thought", tint = "BLUE", chapter = "Intro",
                createdAt = 500, updatedAt = 600, wireId = null, chapterPath = "intro.md",
            ),
        )
        md.bookmarks().upsert(
            MdBookmark(
                bookId = "b1", chapterId = "c1", anchor = "b:3:0.4", createdAt = 700,
                text = "a ribbon", chapter = "Intro", wireId = null, chapterPath = "intro.md",
                bookmarkId = "b_legacy",
            ),
        )

        // An old build writes local keys because the rows have no wire id yet.
        val legacyContents = repository(key = null).exportContents()
        val legacyBackup = legacyContents.books.single { MdShelfBridge.isMarkdownUrl(it.bookId) }
        assertEquals(setOf("n_legacy", "b_legacy"), legacyBackup.annotations.map { it.id }.toSet())

        md.notes().delete("n_legacy")
        md.bookmarks().deleteById("b_legacy")

        val restored = repository("device-a").importContents(legacyContents)
        assertEquals(BackupResult.Imported(added = 2, alreadyHere = 0), restored)

        val note = md.notes().list("b1").single()
        assertEquals("the legacy row keeps its local id", "n_legacy", note.noteId)
        assertEquals(MdWireId.forNote("device-a", "n_legacy"), note.wireId)
        assertNotNull(note.wireId)
        assertTrue(note.wireId!!.startsWith("md1-"))
        assertTrue(note.wireId!!.toByteArray(Charsets.UTF_8).size <= 64)
        assertEquals("NOTE", note.kind)
        assertEquals("a thought", note.note)
        assertEquals("intro.md", note.chapterPath)

        val bookmark = md.bookmarks().list("b1").single()
        assertEquals("the legacy ribbon keeps its local id", "b_legacy", bookmark.bookmarkId)
        assertEquals(MdWireId.forBookmark("device-a", "b1", "c1", "b:3:0.4"), bookmark.wireId)
        assertTrue("an old b_ key still gets a newly minted md1- wire id", bookmark.wireId!!.startsWith("md1-"))
        assertNotNull(bookmark.wireId)
        assertEquals("intro.md", bookmark.chapterPath)

        // Restoring again does not re-mint or duplicate anything.
        val again = repository("device-a").importContents(legacyContents)
        assertEquals(BackupResult.Imported(added = 0, alreadyHere = 2), again)
        assertEquals(1, md.notes().list("b1").size)
        assertEquals(1, md.bookmarks().list("b1").size)
        assertEquals(note.wireId, md.notes().get("n_legacy")?.wireId)
        assertEquals(bookmark.wireId, md.bookmarks().get("b_legacy")?.wireId)

        // Without a device key the rows stay unassigned rather than guessing one.
        md.notes().delete("n_legacy")
        md.bookmarks().deleteById("b_legacy")
        assertEquals(BackupResult.Imported(added = 2, alreadyHere = 0), repository(key = null).importContents(legacyContents))
        assertEquals("n_legacy", md.notes().list("b1").single().noteId)
        assertNull(md.notes().list("b1").single().wireId)
        assertEquals("b_legacy", md.bookmarks().list("b1").single().bookmarkId)
        assertNull(md.bookmarks().list("b1").single().wireId)
    }

    @Test
    fun `exporting assigns a missing wire id before the file is written`() = runBlocking {
        seedBook()
        md.notes().upsert(
            MdNote(
                noteId = "n_raw", bookId = "b1", chapterId = "c1", anchor = "r:1:2", kind = "HIGHLIGHT",
                selectedText = "the passage", tint = "YELLOW", chapter = "Intro", createdAt = 100,
                updatedAt = 100, wireId = null, chapterPath = "intro.md",
            ),
        )
        md.bookmarks().upsert(
            MdBookmark(
                bookId = "b1", chapterId = "c1", anchor = "b:3:0.4", createdAt = 200,
                text = "a ribbon", chapter = "Intro", wireId = null, chapterPath = "intro.md",
                bookmarkId = "b_raw",
            ),
        )

        val contents = repository("device-a").exportContents()
        val backedUp = contents.books.single { MdShelfBridge.isMarkdownUrl(it.bookId) }
        val noteWire = MdWireId.forNote("device-a", "n_raw")
        val bookmarkWire = MdWireId.forBookmark("device-a", "b1", "c1", "b:3:0.4")
        assertEquals(setOf(noteWire, bookmarkWire), backedUp.annotations.map { it.id }.toSet())

        val storedNote = md.notes().get("n_raw")!!
        val storedBookmark = md.bookmarks().get("b_raw")!!
        assertEquals(noteWire, storedNote.wireId)
        assertEquals(bookmarkWire, storedBookmark.wireId)
        assertEquals("n_raw", storedNote.noteId)
        assertEquals("b_raw", storedBookmark.bookmarkId)
    }

    @Test
    fun `restoring markdown marks signals a book sync once for the restored book`() = runBlocking {
        seedBook()
        newMarkdownMarks()
        val contents = repository("device-a").exportContents()
        val note = md.notes().list("b1").single()
        val bookmark = md.bookmarks().list("b1").single()
        md.notes().delete(note.noteId)
        md.bookmarks().deleteById(bookmark.bookmarkId)

        val asked = mutableListOf<String>()
        val repo = AnnotationBackupRepository(
            context,
            library.annotationDao(),
            library.bookDao(),
            requestBookSync = { url -> asked += url },
        ).apply {
            markdown = md
            deviceKey = { "device-a" }
        }
        val restored = repo.importContents(contents)
        assertEquals(BackupResult.Imported(added = 2, alreadyHere = 0), restored)
        assertEquals(listOf(MdShelfBridge.urlFor("b1")), asked)

        // A second restore of the same file adds nothing and asks for nothing.
        val again = repo.importContents(contents)
        assertEquals(BackupResult.Imported(added = 0, alreadyHere = 2), again)
        assertEquals(listOf(MdShelfBridge.urlFor("b1")), asked)
    }

    @Test
    fun `a legacy remote wire id survives backup restore verbatim`() = runBlocking {
        seedBook()
        val legacyNote = "legacy.id/one"
        val legacyBookmark = "legacy.id/two"
        // Inbound rows from a server that hands out legacy ids with dots and
        // slashes: their wire id is the protocol identity, not a local key.
        md.notes().upsert(
            MdNote(
                noteId = legacyNote, bookId = "b1", chapterId = "c1", anchor = "r:1:2", kind = "HIGHLIGHT",
                selectedText = "the passage", tint = "YELLOW", chapter = "Intro", createdAt = 500,
                updatedAt = 600, wireId = legacyNote, chapterPath = "intro.md",
            ),
        )
        md.bookmarks().upsert(
            MdBookmark(
                bookId = "b1", chapterId = "c1", anchor = "b:3:0.4", createdAt = 700,
                text = "a ribbon", chapter = "Intro", wireId = legacyBookmark, chapterPath = "intro.md",
                bookmarkId = legacyBookmark,
            ),
        )

        val contents = repository("device-a").exportContents()
        val backedUp = contents.books.single { MdShelfBridge.isMarkdownUrl(it.bookId) }
        assertEquals(setOf(legacyNote, legacyBookmark), backedUp.annotations.map { it.id }.toSet())

        md.notes().delete(legacyNote)
        md.bookmarks().deleteById(legacyBookmark)
        val restored = repository("device-a").importContents(contents)
        assertEquals(BackupResult.Imported(added = 2, alreadyHere = 0), restored)

        val note = md.notes().list("b1").single()
        assertEquals("a legacy note keeps its id as the local key", legacyNote, note.noteId)
        assertEquals("a legacy note keeps its wire id", legacyNote, note.wireId)
        assertFalse("no md1- id may be minted for a remote legacy note", note.wireId!!.startsWith("md1-"))

        val bookmark = md.bookmarks().list("b1").single()
        assertEquals("a legacy ribbon keeps its id as the local key", legacyBookmark, bookmark.bookmarkId)
        assertEquals("a legacy ribbon keeps its wire id", legacyBookmark, bookmark.wireId)
        assertFalse("no md1- id may be minted for a remote legacy ribbon", bookmark.wireId!!.startsWith("md1-"))

        // Restoring the same file again recognises both rows as already here.
        val again = repository("device-a").importContents(contents)
        assertEquals(BackupResult.Imported(added = 0, alreadyHere = 2), again)
        assertEquals(1, md.notes().list("b1").size)
        assertEquals(1, md.bookmarks().list("b1").size)
        assertEquals(legacyNote, md.notes().list("b1").single().wireId)
        assertEquals(legacyBookmark, md.bookmarks().list("b1").single().wireId)
    }

    @Test
    fun `an old h_ highlight key is still upgraded to a minted md1 wire id`() = runBlocking {
        seedBook()
        md.notes().upsert(
            MdNote(
                noteId = "h_legacy", bookId = "b1", chapterId = "c1", anchor = "r:1:2", kind = "HIGHLIGHT",
                selectedText = "the passage", tint = "YELLOW", chapter = "Intro", createdAt = 500,
                updatedAt = 600, wireId = null, chapterPath = "intro.md",
            ),
        )
        val contents = repository(key = null).exportContents()
        val backedUp = contents.books.single { MdShelfBridge.isMarkdownUrl(it.bookId) }
        assertEquals(listOf("h_legacy"), backedUp.annotations.map { it.id })
        md.notes().delete("h_legacy")

        val restored = repository("device-a").importContents(contents)
        assertEquals(BackupResult.Imported(added = 1, alreadyHere = 0), restored)
        val note = md.notes().list("b1").single()
        assertEquals("h_legacy", note.noteId)
        assertEquals(MdWireId.forNote("device-a", "h_legacy"), note.wireId)
        assertTrue(note.wireId!!.startsWith("md1-"))
    }

    @Test
    fun `restored markdown marks belong to the connected account or stay unowned with none`() = runBlocking {
        seedBook()
        newMarkdownMarks()
        val contents = repository("device-a").exportContents()
        val note = md.notes().list("b1").single()
        val bookmark = md.bookmarks().list("b1").single()

        md.notes().delete(note.noteId)
        md.bookmarks().deleteById(bookmark.bookmarkId)
        val restoredA = repository("device-a", account = "acct-A").importContents(contents)
        assertEquals(BackupResult.Imported(added = 2, alreadyHere = 0), restoredA)
        assertEquals("acct-A", md.notes().list("b1").single().ownerAccount)
        assertEquals("acct-A", md.bookmarks().list("b1").single().ownerAccount)
        assertTrue("the new account cannot see them", md.notes().listVisible("b1", "acct-B").isEmpty())

        // Restore again with no liseur-sync connection: new rows are unowned.
        md.notes().delete(note.wireId!!)
        md.bookmarks().deleteById(bookmark.wireId!!)
        val restoredNone = repository("device-a", account = null).importContents(contents)
        assertEquals(BackupResult.Imported(added = 2, alreadyHere = 0), restoredNone)
        assertNull("no connection means unowned", md.notes().list("b1").single().ownerAccount)
        assertNull(md.bookmarks().list("b1").single().ownerAccount)
    }
}
