package com.chmouel.liseur.data.markdown

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.liseursync.MdAnnotationWire
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.json.JSONObject
import org.json.JSONArray

/**
 * The repository's local half of annotation sync: one row per mark through
 * kind changes, wire ids assigned once without moving local keys, bookmarks
 * toggled by their local row, and both kinds keeping their rows when a
 * download is removed.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdAnnotationRepositoryTest {

    private lateinit var context: Context
    private lateinit var md: MdDatabase
    private var clock = 10_000L

    @Before
    fun open() {
        context = ApplicationProvider.getApplicationContext()
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
    }

    @After
    fun close() {
        md.close()
    }

    private suspend fun seedBook(bookId: String = "b1") {
        val one = if (bookId == "b1") "c1" else "c1_$bookId"
        val two = if (bookId == "b1") "c2" else "c2_$bookId"
        md.books().upsert(
            MdBook(bookId = bookId, title = "A book", author = "", source = "ZIP", rootPath = "/tmp/$bookId"),
        )
        md.chapters().insertAll(
            listOf(
                MdChapter(
                    chapterId = one, bookId = bookId, orderSort = 0, ident = "chapters/01.md",
                    title = "One", level = 0, markdown = "# One", html = "<h1>One</h1>", anchor = "c1",
                ),
                MdChapter(
                    chapterId = two, bookId = bookId, orderSort = 1, ident = "chapters/02.md",
                    title = "Two", level = 1, markdown = "# Two", html = "<h1>Two</h1>", anchor = "c2",
                ),
            ),
        )
    }

    private fun repo(key: String? = "device-a") =
        MdAnnotationRepository(md, deviceKey = { key }, now = { clock })

    @Test
    fun `clearing a note's body turns the same row into a highlight and back`() = runBlocking {
        seedBook()
        val annotations = repo()
        val ref = MdAnchorRef(selector = "body > p:nth-of-type(3)", before = "before", highlight = "the passage", after = "after")

        annotations.saveNote("b1", "c1", "One", "the passage", "my thought", "YELLOW", "r:1:2", ref)
        val created = md.notes().list("b1").single()
        assertTrue(created.noteId.startsWith("n_"))
        assertEquals("NOTE", created.kind)
        assertEquals("my thought", created.note)
        assertEquals("chapters/01.md", created.chapterPath)
        assertEquals(MdWireId.forNote("device-a", created.noteId), created.wireId)
        assertEquals(clock, created.createdAt)
        assertEquals(clock, created.updatedAt)

        // Body cleared: same row, same ids, same creation time; it is now a
        // plain highlight with the colour the user picked.
        clock += 1_000
        annotations.saveNote("b1", "c1", "One", "the passage", "", "BLUE", "r:1:2")
        val cleared = md.notes().list("b1").single()
        assertEquals(created.noteId, cleared.noteId)
        assertEquals(created.wireId, cleared.wireId)
        assertEquals(created.createdAt, cleared.createdAt)
        assertEquals(clock, cleared.updatedAt)
        assertEquals("HIGHLIGHT", cleared.kind)
        assertNull(cleared.note)
        assertEquals("BLUE", cleared.tint)
        assertEquals("the passage", cleared.selectedText)
        assertEquals("chapters/01.md", cleared.chapterPath)
        assertEquals("body > p:nth-of-type(3)", cleared.selector)

        // Filling it back in edits the same row again: one row, one wire id.
        clock += 1_000
        annotations.saveNote("b1", "c1", "One", "the passage", "edited again", "BLUE", "r:1:2")
        val refilled = md.notes().list("b1").single()
        assertEquals(created.noteId, refilled.noteId)
        assertEquals(created.wireId, refilled.wireId)
        assertEquals(created.createdAt, refilled.createdAt)
        assertEquals(clock, refilled.updatedAt)
        assertEquals("NOTE", refilled.kind)
        assertEquals("edited again", refilled.note)
        assertEquals("BLUE", refilled.tint)

        // Saving a plain highlight on that passage also stays on the row.
        clock += 1_000
        annotations.saveHighlight("b1", "c1", "One", "the passage", "GREEN", "r:1:2")
        val highlighted = md.notes().list("b1").single()
        assertEquals(created.noteId, highlighted.noteId)
        assertEquals(created.wireId, highlighted.wireId)
        assertEquals("HIGHLIGHT", highlighted.kind)
        assertNull(highlighted.note)
        assertEquals("GREEN", highlighted.tint)
        assertEquals(clock, highlighted.updatedAt)
    }

    @Test
    fun `recolour writes updated_at and keeps the row`() = runBlocking {
        seedBook()
        val annotations = repo()
        annotations.saveHighlight("b1", "c1", "One", "passage", "YELLOW", "r:1:2")
        val before = md.notes().list("b1").single()
        clock += 500
        annotations.recolour(before, "PINK")
        val after = md.notes().list("b1").single()
        assertEquals(before.noteId, after.noteId)
        assertEquals(before.wireId, after.wireId)
        assertEquals("PINK", after.tint)
        assertEquals(clock, after.updatedAt)
        assertEquals(before.createdAt, after.createdAt)
    }

    @Test
    fun `a migrated note gets its wire id once and keeps its primary key`() = runBlocking {
        seedBook()
        var key: String? = null
        val annotations = MdAnnotationRepository(md, deviceKey = { key }, now = { clock })
        annotations.saveNote("b1", "c1", "One", "the passage", "my thought", "YELLOW", "r:1:2")
        val migrated = md.notes().list("b1").single()
        assertNull("no device key means no wire id yet", migrated.wireId)
        assertEquals("chapters/01.md", migrated.chapterPath)

        assertNull(annotations.ensureWireId(migrated))
        assertNull(md.notes().get(migrated.noteId)?.wireId)

        key = "device-a"
        val wire = annotations.ensureWireId(migrated)
        assertEquals(MdWireId.forNote("device-a", migrated.noteId), wire)
        assertTrue(wire!!.startsWith("md1-"))
        assertEquals(36, wire.toByteArray(Charsets.UTF_8).size)
        val stored = md.notes().get(migrated.noteId)!!
        assertEquals(migrated.noteId, stored.noteId)
        assertEquals(wire, stored.wireId)
        assertEquals(migrated.createdAt, stored.createdAt)
        assertEquals(migrated.updatedAt, stored.updatedAt)
        assertEquals(migrated.note, stored.note)

        // Already assigned: later calls and another device key cannot change it.
        assertEquals(wire, annotations.ensureWireId(stored))
        key = "device-b"
        assertEquals(wire, annotations.ensureWireId(stored))
        assertEquals(0, annotations.assignMissingWireIds())
        assertEquals(wire, md.notes().get(migrated.noteId)?.wireId)
        assertNotEquals(MdWireId.forNote("device-b", migrated.noteId), stored.wireId)

        // Dropping the account's sync state does not touch the row or its wire id.
        val store = MdAnnotationStore(md)
        store.put(MdAnnotationSync("acct-1", wire, "b1", "work-1", rev = 1, seq = 5, updatedAt = 1))
        MdSyncStore(md).forgetAccount("acct-1")
        assertTrue(store.rows("acct-1").isEmpty())
        assertEquals(wire, md.notes().get(migrated.noteId)?.wireId)
        assertEquals(1, md.notes().list("b1").size)
    }

    @Test
    fun `a migrated bookmark gets a wire id once without changing its bookmark id`() = runBlocking {
        seedBook()
        val migrated = MdBookmark(
            bookId = "b1",
            chapterId = "c1",
            anchor = "b:2:0.5",
            createdAt = 3_000,
            text = "where I stopped",
            chapter = "One",
            bookmarkId = "b_0123456789abcdef",
            chapterPath = null,
        )
        md.bookmarks().upsert(migrated)
        assertNull(migrated.wireId)

        val devNull = MdAnnotationRepository(md, deviceKey = { null }, now = { clock })
        assertNull(devNull.ensureWireId(migrated))

        val annotations = repo("device-a")
        val wire = annotations.ensureWireId(migrated)
        assertEquals(MdWireId.forBookmark("device-a", "b1", "c1", "b:2:0.5"), wire)
        val stored = md.bookmarks().list("b1").single()
        assertEquals("b_0123456789abcdef", stored.bookmarkId)
        assertEquals(wire, stored.wireId)
        assertEquals(3_000, stored.createdAt)
        assertEquals("where I stopped", stored.text)

        // Second call, other device key: unchanged.
        assertEquals(wire, annotations.ensureWireId(stored))
        assertEquals(wire, repo("device-b").ensureWireId(stored))
        assertEquals(wire, md.bookmarks().get("b_0123456789abcdef")?.wireId)
    }

    @Test
    fun `assignMissingWireIds fills every unassigned row deterministically`() = runBlocking {
        seedBook()
        md.notes().upsert(
            MdNote(
                noteId = "n_migrated", bookId = "b1", chapterId = "c1", anchor = "r:1:2",
                kind = "NOTE", selectedText = "passage", note = "thought", createdAt = 1,
            ),
        )
        md.notes().upsert(
            MdNote(
                noteId = "h_migrated", bookId = "b1", chapterId = "c1", anchor = "r:3:4",
                kind = "HIGHLIGHT", selectedText = "passage", createdAt = 2,
            ),
        )
        md.bookmarks().upsert(
            MdBookmark(
                bookId = "b1", chapterId = "c1", anchor = "b:1:0.1", createdAt = 3,
                text = "one", bookmarkId = "b_migrated_1",
            ),
        )
        md.bookmarks().upsert(
            MdBookmark(
                bookId = "b1", chapterId = "c2", anchor = "b:2:0.2", createdAt = 4,
                text = "two", bookmarkId = "b_migrated_2",
            ),
        )

        val annotations = repo("device-a")
        assertEquals(4, annotations.assignMissingWireIds())

        val notes = md.notes().list("b1").associateBy { it.noteId }
        val bookmarks = md.bookmarks().list("b1").associateBy { it.bookmarkId }
        assertEquals(setOf("n_migrated", "h_migrated"), notes.keys)
        assertEquals(setOf("b_migrated_1", "b_migrated_2"), bookmarks.keys)
        val all = notes.values.map { it.wireId!! } + bookmarks.values.map { it.wireId!! }
        assertEquals(4, all.toSet().size)
        assertTrue(all.all { it.startsWith("md1-") && it.toByteArray(Charsets.UTF_8).size <= 64 })
        assertEquals(MdWireId.forNote("device-a", "n_migrated"), notes.getValue("n_migrated").wireId)
        assertEquals(MdWireId.forNote("device-a", "h_migrated"), notes.getValue("h_migrated").wireId)
        assertEquals(
            MdWireId.forBookmark("device-a", "b1", "c1", "b:1:0.1"),
            bookmarks.getValue("b_migrated_1").wireId,
        )
        assertEquals(
            MdWireId.forBookmark("device-a", "b1", "c2", "b:2:0.2"),
            bookmarks.getValue("b_migrated_2").wireId,
        )

        assertEquals(0, annotations.assignMissingWireIds())
        assertEquals(all.toSet(), (md.notes().list("b1").map { it.wireId } + md.bookmarks().list("b1").map { it.wireId }).toSet())
        // Without any device key nothing is assigned.
        md.notes().upsert(
            MdNote(noteId = "n_other", bookId = "b1", chapterId = "c1", anchor = "r:9:10", kind = "HIGHLIGHT", createdAt = 5),
        )
        assertEquals(0, MdAnnotationRepository(md, deviceKey = { null }).assignMissingWireIds())
        assertNull(md.notes().get("n_other")?.wireId)
    }

    @Test
    fun `a new bookmark takes a local id, gets a wire id, and toggles off by its own key`() = runBlocking {
        seedBook()
        val annotations = repo("device-a")
        val ref = MdAnchorRef(selector = "body > p:nth-of-type(2)", before = "b", highlight = "passage", after = "a")

        annotations.toggleBookmark("b1", "c1", "One", "passage", "b:3:0.4", ref)
        val created = md.bookmarks().list("b1").single()
        val expectedId = bookmarkIdFor("b1", "c1", "b:3:0.4")
        assertEquals(expectedId, created.bookmarkId)
        assertTrue(created.bookmarkId.startsWith("b_"))
        assertEquals(MdWireId.forBookmark("device-a", "b1", "c1", "b:3:0.4"), created.wireId)
        assertEquals("chapters/01.md", created.chapterPath)
        assertEquals("passage", created.text)
        assertEquals("One", created.chapter)
        assertEquals("body > p:nth-of-type(2)", created.selector)
        assertEquals(clock, created.createdAt)

        // Second tap on the same place removes the local ribbon.
        annotations.toggleBookmark("b1", "c1", "One", "passage", "b:3:0.4", ref)
        assertTrue(md.bookmarks().list("b1").isEmpty())

        // Tap again: a fresh local ribbon with the same deterministic ids.
        clock += 1_000
        annotations.toggleBookmark("b1", "c1", "One", "passage", "b:3:0.4", ref)
        val again = md.bookmarks().list("b1").single()
        assertEquals(expectedId, again.bookmarkId)
        assertEquals(created.wireId, again.wireId)
        assertEquals(clock, again.createdAt)
    }

    @Test
    fun `a local bookmark and a remote one on the same place coexist and the local toggle leaves the remote`() = runBlocking {
        seedBook()
        val annotations = repo("device-a")
        val anchor = "b:4:0.25"
        annotations.toggleBookmark("b1", "c1", "One", "local passage", anchor)
        val local = md.bookmarks().list("b1").single()

        val remoteWire = "md1-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val remote = MdBookmark(
            bookId = "b1",
            chapterId = "c1",
            anchor = anchor,
            createdAt = clock - 5_000,
            text = "remote passage",
            chapter = "One",
            wireId = remoteWire,
            chapterPath = "chapters/01.md",
            bookmarkId = remoteWire,
        )
        md.bookmarks().upsert(remote)

        val both = md.bookmarks().list("b1")
        assertEquals(2, both.size)
        assertEquals(setOf(local.bookmarkId, remoteWire), both.map { it.bookmarkId }.toSet())
        assertEquals(setOf(local.wireId, remoteWire), both.map { it.wireId }.toSet())

        // Toggling at that place removes the locally minted ribbon only, even
        // though the remote one is older and shares the exact place.
        annotations.toggleBookmark("b1", "c1", "One", "local passage", anchor)
        val left = md.bookmarks().list("b1").single()
        assertEquals(remoteWire, left.bookmarkId)
        assertEquals(remoteWire, left.wireId)
        assertEquals("remote passage", left.text)
        assertEquals(1, left.let { md.bookmarks().atAnchor("b1", "c1", anchor).size })
    }

    @Test
    fun `a local note edit targets the locally minted row when an inbound copy shares the passage`() = runBlocking {
        seedBook()
        val annotations = repo("device-a")
        annotations.saveNote("b1", "c1", "One", "the passage", "local thought", "YELLOW", "r:1:2")
        val local = md.notes().list("b1").single()

        val remoteWire = "md1-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        md.notes().upsert(
            MdNote(
                noteId = remoteWire,
                bookId = "b1",
                chapterId = "c1",
                anchor = "r:1:2",
                kind = "NOTE",
                selectedText = "the passage",
                note = "remote thought",
                tint = "BLUE",
                createdAt = clock - 5_000,
                updatedAt = clock - 5_000,
                wireId = remoteWire,
                chapterPath = "chapters/01.md",
            ),
        )
        assertEquals(2, md.notes().forChapter("b1", "c1").size)

        clock += 1_000
        annotations.saveNote("b1", "c1", "One", "the passage", "local edited", "GREEN", "r:1:2")
        val rows = md.notes().forChapter("b1", "c1").associateBy { it.noteId }
        assertEquals(2, rows.size)
        assertEquals(local.noteId, rows.getValue(local.noteId).noteId)
        assertEquals("local edited", rows.getValue(local.noteId).note)
        assertEquals(local.wireId, rows.getValue(local.noteId).wireId)
        assertEquals("remote thought", rows.getValue(remoteWire).note)
        assertEquals(remoteWire, rows.getValue(remoteWire).wireId)
    }

    @Test
    fun `deleting a note or bookmark removes only the local row named`() = runBlocking {
        seedBook()
        val annotations = repo("device-a")
        annotations.saveHighlight("b1", "c1", "One", "passage", "YELLOW", "r:1:2")
        val note = md.notes().list("b1").single()
        annotations.deleteNote(note.noteId)
        assertTrue(md.notes().list("b1").isEmpty())

        val anchor = "b:5:0.5"
        val remoteWire = "md1-cccccccccccccccccccccccccccccccc"
        annotations.toggleBookmark("b1", "c1", "One", "local", anchor)
        md.bookmarks().upsert(
            MdBookmark(
                bookId = "b1", chapterId = "c1", anchor = anchor, createdAt = 100,
                text = "remote", bookmarkId = remoteWire, wireId = remoteWire,
            ),
        )
        val local = md.bookmarks().list("b1").single { it.bookmarkId.startsWith("b_") }
        annotations.deleteBookmark(local)
        val left = md.bookmarks().list("b1").single()
        assertEquals(remoteWire, left.bookmarkId)
        assertEquals(remoteWire, left.wireId)
        assertEquals("remote", left.text)
    }

    @Test
    fun `removing a book's download keeps both kinds of mark and the view queries find them again after re-download`() = runBlocking {
        seedBook()
        val annotations = repo("device-a")
        annotations.saveNote("b1", "c1", "One", "the passage", "my thought", "YELLOW", "r:1:2")
        annotations.toggleBookmark("b1", "c1", "One", "passage", "b:3:0.4")
        md.assets().upsertAll(listOf(MdAsset(bookId = "b1", relPath = "a.png", filePath = "/tmp/a.png", type = "image")))
        md.progress().upsert(MdProgress(bookId = "b1", chapterId = "c1", anchor = "r:1:2", updatedAt = 1))

        val notesBefore = md.notes().list("b1")
        val bookmarksBefore = md.bookmarks().list("b1")

        md.books().delete("b1")

        assertNull(md.books().get("b1"))
        assertTrue(md.chapters().list("b1").isEmpty())
        assertTrue(md.assets().list("b1").isEmpty())
        assertNull(md.progress().get("b1"))
        assertEquals(notesBefore, md.notes().list("b1"))
        assertEquals(bookmarksBefore, md.bookmarks().list("b1"))
        assertEquals(notesBefore, annotations.notes("b1").first())
        assertEquals(bookmarksBefore, annotations.bookmarks("b1").first())

        // The same edition comes back: same bookId and the same chapter ids
        // derived from the same idents.
        seedBook()
        val chapters = md.chapters().list("b1")
        assertEquals(listOf("c1", "c2"), chapters.map { it.chapterId })
        assertEquals(notesBefore, md.notes().list("b1"))
        assertEquals(bookmarksBefore, md.bookmarks().list("b1"))
        assertEquals(notesBefore, md.notes().forChapter("b1", chapters.first().chapterId))
        assertEquals(bookmarksBefore, md.bookmarks().atAnchor("b1", "c1", "b:3:0.4"))

        // A different book id does not inherit them.
        seedBook("b2")
        assertTrue(md.notes().list("b2").isEmpty())
        assertTrue(md.bookmarks().list("b2").isEmpty())
    }

    @Test
    fun `sync state around annotations is basic read write and per account`() = runBlocking {
        seedBook()
        val store = MdAnnotationStore(md)
        val row = MdAnnotationSync(
            accountKey = "acct-a",
            wireId = "md1-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            bookId = "b1",
            workId = "work-1",
            rev = 2,
            seq = 9,
            ackedFingerprint = "fp-a",
            updatedAt = 100,
        )
        store.put(row)
        val secondWire = "md1-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        store.put(
            row.copy(
                wireId = secondWire,
                pendingKind = MdAnnotationSync.PENDING_WRITE,
                pendingJson = "{\"id\":\"x\"}",
                pendingRev = 2,
                pendingFingerprint = "fp-b",
            ),
        )
        assertEquals(2, store.rows("acct-a").size)
        assertEquals(1, store.pending("acct-a").size)
        assertEquals("fp-b", store.pending("acct-a").single().pendingFingerprint)
        assertEquals("{\"id\":\"x\"}", store.row("acct-a", secondWire)?.pendingJson)
        assertTrue(store.rows("acct-b").isEmpty())

        store.putCursor(MdAnnotationCursor("acct-a", highWater = 90, nextSince = 50, reconciledAt = 1000))
        val cursor = store.cursor("acct-a")!!
        assertEquals(90L, cursor.highWater)
        assertEquals(50L, cursor.nextSince)
        assertEquals(1000L, cursor.reconciledAt)

        store.putWork(MdAnnotationWork("acct-a", "work-1", reconciledAt = 2000))
        assertEquals(2000L, store.work("acct-a", "work-1")?.reconciledAt)

        // Clearing the account drops the three annotation tables' rows only.
        MdSyncStore(md).forgetAccount("acct-a")
        assertTrue(store.rows("acct-a").isEmpty())
        assertNull(store.cursor("acct-a"))
        assertTrue(store.works("acct-a").isEmpty())

        // Rekey moves rows only when the target account has nothing in either
        // stream's tables.
        store.put(row)
        store.putCursor(MdAnnotationCursor("acct-a", highWater = 5, nextSince = 3, reconciledAt = 10))
        store.putWork(MdAnnotationWork("acct-a", "work-1", reconciledAt = 20))
        val sync = MdSyncStore(md)
        sync.establish("acct-a", MdSyncStream.POSITIONS, 7, now = 30)
        assertTrue(sync.rekeyAccount("acct-a", "acct-b"))
        assertTrue(store.rows("acct-a").isEmpty())
        assertEquals(1, store.rows("acct-b").size)
        assertEquals(5L, store.cursor("acct-b")?.highWater)
        assertEquals("work-1", store.works("acct-b").single().workId)
        assertEquals(7L, sync.cursor("acct-b", MdSyncStream.POSITIONS))

        // acct-b is now occupied: rekeying another account onto it changes nothing.
        store.put(row.copy(accountKey = "acct-c"))
        assertFalse(sync.rekeyAccount("acct-c", "acct-b"))
        assertEquals(1, store.rows("acct-c").size)
        assertEquals(1, store.rows("acct-b").size)
    }

    @Test
    fun `every local write commits first and then reports the book once`() = runBlocking {
        seedBook()
        val changed = mutableListOf<String>()
        val annotations = MdAnnotationRepository(
            md,
            deviceKey = { "device-a" },
            now = { clock },
            onLocalChanged = { bookId -> changed += bookId },
        )

        annotations.saveHighlight("b1", "c1", "One", "passage", "YELLOW", "r:1:2")
        assertEquals(listOf("b1"), changed)
        val highlighted = md.notes().list("b1").single()
        clock += 1_000
        annotations.recolour(highlighted, "PINK")
        assertEquals(listOf("b1", "b1"), changed)
        assertEquals("PINK", md.notes().get(highlighted.noteId)?.tint)

        clock += 1_000
        annotations.toggleBookmark("b1", "c1", "One", "passage", "b:1:0.2")
        assertEquals(3, changed.size)
        clock += 1_000
        annotations.toggleBookmark("b1", "c1", "One", "passage", "b:1:0.2")
        assertEquals(4, changed.size)
        assertTrue(md.bookmarks().list("b1").isEmpty())

        clock += 1_000
        annotations.saveNote("b1", "c1", "One", "passage", "a thought", "BLUE", "r:3:9")
        assertEquals(5, changed.size)
        val noted = md.notes().list("b1").first { it.kind == MdAnnotationRepository.NOTE }
        clock += 1_000
        annotations.saveNote("b1", "c1", "One", "passage", "", "BLUE", "r:3:9")
        assertEquals(6, changed.size)
        assertEquals(MdAnnotationRepository.HIGHLIGHT, md.notes().get(noted.noteId)?.kind)

        clock += 1_000
        annotations.deleteNote(noted.noteId)
        assertEquals(7, changed.size)
        assertNull(md.notes().get(noted.noteId))
        // Deleting something that is not there changes nothing and reports nothing.
        annotations.deleteNote(noted.noteId)
        assertEquals(7, changed.size)

        clock += 1_000
        annotations.toggleBookmark("b1", "c1", "One", "passage", "b:1:0.2")
        assertEquals(8, changed.size)
        val ribbonAgain = md.bookmarks().list("b1").single()
        clock += 1_000
        annotations.deleteBookmark(ribbonAgain)
        assertEquals(9, changed.size)
        assertTrue(md.bookmarks().list("b1").isEmpty())
        annotations.deleteBookmark(ribbonAgain)
        assertEquals(9, changed.size)
        assertEquals(9, changed.count { it == "b1" })
    }

    @Test
    fun `recolour gives a migrated row its wire id once without moving its key`() = runBlocking {
        seedBook()
        md.notes().upsert(
            MdNote(
                noteId = "n_old",
                bookId = "b1",
                chapterId = "c1",
                anchor = "r:1:2",
                kind = "HIGHLIGHT",
                selectedText = "passage",
                tint = "YELLOW",
                chapter = "One",
                createdAt = 100,
                updatedAt = 100,
                wireId = null,
                chapterPath = "chapters/01.md",
            ),
        )
        val changed = mutableListOf<String>()
        val annotations = MdAnnotationRepository(
            md,
            deviceKey = { "device-a" },
            now = { clock },
            onLocalChanged = { changed += it },
        )
        val migrated = md.notes().get("n_old")!!
        annotations.recolour(migrated, "PURPLE")
        val after = md.notes().get("n_old")!!
        assertEquals("n_old", after.noteId)
        assertEquals(MdWireId.forNote("device-a", "n_old"), after.wireId)
        assertEquals("PURPLE", after.tint)
        assertEquals(clock, after.updatedAt)
        assertEquals(100, after.createdAt)
        assertEquals(listOf("b1"), changed)

        clock += 1_000
        annotations.recolour(after.copy(tint = "YELLOW"), "ORANGE")
        val again = md.notes().get("n_old")!!
        assertEquals(after.wireId, again.wireId)
        assertEquals("ORANGE", again.tint)
        assertEquals(2, changed.size)
    }

    @Test
    fun `recolour fills the chapter path of a migrated row that lost it`() = runBlocking {
        seedBook()
        md.notes().upsert(
            MdNote(
                noteId = "n_migrated",
                bookId = "b1",
                chapterId = "c1",
                anchor = "r:1:2",
                kind = "HIGHLIGHT",
                selectedText = "passage",
                tint = "YELLOW",
                chapter = "One",
                createdAt = 100,
                updatedAt = 100,
                wireId = null,
                chapterPath = null,
            ),
        )
        val annotations = repo()
        annotations.recolour(md.notes().get("n_migrated")!!, "PURPLE")
        val after = md.notes().get("n_migrated")!!
        assertEquals("n_migrated", after.noteId)
        assertEquals(MdWireId.forNote("device-a", "n_migrated"), after.wireId)
        assertEquals("the chapter row supplies the missing path", "chapters/01.md", after.chapterPath)
        assertEquals("PURPLE", after.tint)
    }

    @Test
    fun `clearing a note turns the same wire item into a bodyless highlight and refilling edits it`() = runBlocking {
        seedBook()
        val annotations = repo()
        val work = "work-1"
        val edition = "edition-1"
        annotations.saveNote("b1", "c1", "One", "the passage", "my thought", "BLUE", "b:3:0.4")
        val noted = md.notes().list("b1").single()
        val first = MdAnnotationWire.item(noted, work, edition, baseRev = 0, chapterIndex = 0, chapterCount = 2)!!
        assertEquals(noted.wireId, first.id)
        val firstSent = JSONObject(first.json)
        assertEquals("highlight", firstSent.getString("kind"))
        assertEquals("my thought", firstSent.getString("body"))
        assertEquals("blue", firstSent.getString("color"))
        assertEquals(0.2, firstSent.getDouble("progression"), 1e-12)

        clock += 1_000
        annotations.saveNote("b1", "c1", "One", "the passage", "", "BLUE", "b:3:0.4")
        val cleared = md.notes().list("b1").single()
        assertEquals("HIGHLIGHT", cleared.kind)
        val second = MdAnnotationWire.item(cleared, work, edition, baseRev = 1, chapterIndex = 0, chapterCount = 2)!!
        assertEquals(first.id, second.id)
        assertEquals(1, second.baseRev)
        val secondSent = JSONObject(second.json)
        assertEquals("highlight", secondSent.getString("kind"))
        assertEquals("blue", secondSent.getString("color"))
        assertEquals("the passage", secondSent.getString("excerpt"))
        assertFalse(secondSent.has("body"))
        assertNotEquals(first.fingerprint, second.fingerprint)

        clock += 1_000
        annotations.saveNote("b1", "c1", "One", "the passage", "filled again", "BLUE", "b:3:0.4")
        val refilled = md.notes().list("b1").single()
        assertEquals("NOTE", refilled.kind)
        assertEquals(noted.noteId, refilled.noteId)
        assertEquals(noted.wireId, refilled.wireId)
        assertEquals(noted.createdAt, refilled.createdAt)
        val third = MdAnnotationWire.item(refilled, work, edition, baseRev = 2, chapterIndex = 0, chapterCount = 2)!!
        assertEquals(first.id, third.id)
        assertEquals(2, third.baseRev)
        assertEquals("filled again", JSONObject(third.json).getString("body"))
    }

    @Test
    fun `an overlong note body stays whole locally and is blocked with a body too long marker`() = runBlocking {
        seedBook()
        val annotations = repo()
        val longBody = "a".repeat(16_385)
        val longSelected = "汉".repeat(500)
        annotations.saveNote("b1", "c1", "One", longSelected, longBody, "YELLOW", "r:1:2")
        val stored = md.notes().list("b1").single()
        assertEquals(longBody, stored.note)
        assertEquals(longSelected, stored.selectedText)
        assertEquals("chapters/01.md", stored.chapterPath)
        assertEquals(MdWireId.forNote("device-a", stored.noteId), stored.wireId)
        assertEquals(1, md.notes().list("b1").size)

        assertEquals(
            MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.BODY_TOO_LONG),
            MdAnnotationWire.offer(stored, "work-1", "edition-1", 0, 0, 2),
        )
        assertNull(MdAnnotationWire.item(stored, "work-1", "edition-1", 0, 0, 2))

        val excerpt = MdAnnotationWire.excerptOf(stored.selectedText)
        assertEquals(1023, excerpt.toByteArray(Charsets.UTF_8).size)
        assertTrue(longSelected.startsWith(excerpt))
        assertFalse(excerpt.contains('\uFFFD'))

        // Shortening the body makes the very same row sendable again.
        clock += 1_000
        annotations.saveNote("b1", "c1", "One", longSelected, "short now", "YELLOW", "r:1:2")
        val shortened = md.notes().list("b1").single()
        assertEquals(stored.noteId, shortened.noteId)
        assertEquals(stored.wireId, shortened.wireId)
        val offered = MdAnnotationWire.offer(shortened, "work-1", "edition-1", 1, 0, 2)
        assertTrue(offered is MdAnnotationWire.Offer.Sendable)
        val sent = JSONObject((offered as MdAnnotationWire.Offer.Sendable).item.json)
        assertEquals("short now", sent.getString("body"))
        assertEquals(excerpt, sent.getString("excerpt"))
    }

    @Test
    fun `inbound records the wire layer skips leave the local mark untouched`() = runBlocking {
        seedBook()
        val annotations = repo()
        annotations.saveHighlight("b1", "c1", "One", "the passage", "YELLOW", "r:1:2")
        val stored = md.notes().list("b1").single()
        val bad = JSONObject()
            .put("id", stored.wireId)
            .put("rev", 2)
            .put("seq", 9)
            .put("work_id", "work-1")
            .put("kind", "highlight")
            .put("excerpt", "a".repeat(1025))
            .put("color", "YELLOW")
            .put("locator", JSONObject().put("type", "md").put("v", 1).put("path", "chapters/01.md").put("anchor", "r:1:2"))
            .put("client_ts", "2023-11-14T22:13:20.123456Z")
        val page = JSONArray().put(bad).put("not an object")
        assertTrue(MdAnnotationWire.records(page).isEmpty())
        assertEquals(1, md.notes().list("b1").size)
        assertEquals(stored, md.notes().get(stored.noteId))
        assertEquals("YELLOW", md.notes().get(stored.noteId)?.tint)
    }
}
