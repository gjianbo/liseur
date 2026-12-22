package com.chmouel.liseur.data.markdown

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The v7 → v9 upgrade: old marks survive both table rebuilds intact, gain
 * their columns and account ownership, and the new account-keyed sync tables
 * arrive empty. The v8 → v9 step alone backfills ownership from the one
 * position cursor (or leaves it unowned when there is none or several).
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdAnnotationMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        MdDatabase::class.java,
    )

    private data class OldNote(
        val noteId: String,
        val bookId: String,
        val chapterId: String,
        val anchor: String,
        val kind: String,
        val selectedText: String?,
        val note: String?,
        val tint: String?,
        val chapter: String?,
        val createdAt: Long,
        val updatedAt: Long,
        val selector: String?,
        val quoteBefore: String?,
        val quoteAfter: String?,
    )

    private data class OldBookmark(
        val bookId: String,
        val chapterId: String,
        val anchor: String,
        val createdAt: Long,
        val text: String?,
        val chapter: String?,
        val selector: String?,
        val quoteBefore: String?,
        val quoteAfter: String?,
    )

    private val oldNotes = listOf(
        OldNote(
            noteId = "n1",
            bookId = "b1",
            chapterId = "c1",
            anchor = "r:10:20",
            kind = "HIGHLIGHT",
            selectedText = "the passage",
            note = null,
            tint = "YELLOW",
            chapter = "One",
            createdAt = 1_700_000_000_000,
            updatedAt = 1_700_000_001_000,
            selector = "body > p:nth-of-type(3)",
            quoteBefore = "before it",
            quoteAfter = "after it",
        ),
        OldNote(
            noteId = "n2",
            bookId = "b1",
            chapterId = "c1",
            anchor = "0123456789abcdef",
            kind = "NOTE",
            selectedText = "老式哈希锚点",
            note = "a thought",
            tint = "BLUE",
            chapter = "One",
            createdAt = 1_700_000_002_000,
            updatedAt = 1_700_000_003_000,
            selector = null,
            quoteBefore = null,
            quoteAfter = null,
        ),
    )

    private val oldBookmarks = listOf(
        OldBookmark(
            bookId = "b1",
            chapterId = "c1",
            anchor = "b:2:0.5",
            createdAt = 1_700_000_004_000,
            text = "where I stopped",
            chapter = "One",
            selector = "body > p:nth-of-type(7)",
            quoteBefore = "before",
            quoteAfter = "after",
        ),
        OldBookmark(
            bookId = "b1",
            chapterId = "c_missing",
            anchor = "r:40:44",
            createdAt = 1_700_000_005_000,
            text = "a ribbon whose chapter is gone",
            chapter = "Gone",
            selector = null,
            quoteBefore = null,
            quoteAfter = null,
        ),
    )

    private fun seedV7(db: SupportSQLiteDatabase, cursorAccounts: List<String> = emptyList()) {
        db.execSQL(
            "INSERT INTO md_book (book_id, title, author, source, root_path, chapter_count, imported_at) " +
                "VALUES ('b1', 'A book', '', 'ZIP', '/tmp/b1', 1, 1000)",
        )
        db.execSQL(
            "INSERT INTO md_chapter (chapter_id, book_id, order_sort, ident, title, level, markdown, html, anchor) " +
                "VALUES ('c1', 'b1', 0, 'chapters/01.md', 'One', 0, '# One', '<h1>One</h1>', 'a1')",
        )
        for (n in oldNotes) {
            db.execSQL(
                "INSERT INTO md_note (note_id, book_id, chapter_id, anchor, kind, selected_text, note, tint, " +
                    "chapter, created_at, updated_at, selector, quote_before, quote_after) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(
                    n.noteId, n.bookId, n.chapterId, n.anchor, n.kind, n.selectedText, n.note, n.tint,
                    n.chapter, n.createdAt, n.updatedAt, n.selector, n.quoteBefore, n.quoteAfter,
                ),
            )
        }
        for (b in oldBookmarks) {
            db.execSQL(
                "INSERT INTO md_bookmark (book_id, chapter_id, anchor, created_at, text, chapter, selector, " +
                    "quote_before, quote_after) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(
                    b.bookId, b.chapterId, b.anchor, b.createdAt, b.text, b.chapter, b.selector,
                    b.quoteBefore, b.quoteAfter,
                ),
            )
        }
        cursorAccounts.forEach { account ->
            db.execSQL(
                "INSERT INTO md_sync_cursor (account_key, stream, seq, updated_at) " +
                    "VALUES (?, 'positions', 1, 100)",
                arrayOf<Any?>(account),
            )
        }
    }

    private fun seedV8(db: SupportSQLiteDatabase, cursorAccounts: List<String>) {
        db.execSQL(
            "INSERT INTO md_note (note_id, book_id, chapter_id, anchor, kind, selected_text, note, tint, " +
                "chapter, created_at, updated_at, selector, quote_before, quote_after, wire_id, chapter_path) " +
                "VALUES ('n_v8', 'b1', 'c1', 'r:1:2', 'HIGHLIGHT', 'passage v8', NULL, 'YELLOW', 'One', " +
                "100, 200, NULL, NULL, NULL, 'md1-old-wire', 'chapters/01.md')",
        )
        db.execSQL(
            "INSERT INTO md_bookmark (book_id, chapter_id, anchor, created_at, text, chapter, selector, " +
                "quote_before, quote_after, wire_id, chapter_path, bookmark_id) " +
                "VALUES ('b1', 'c1', 'b:1:0.5', 300, 'ribbon v8', 'One', NULL, NULL, NULL, " +
                "'md1-old-ribbon', 'chapters/01.md', 'b_v8')",
        )
        cursorAccounts.forEach { account ->
            db.execSQL(
                "INSERT INTO md_sync_cursor (account_key, stream, seq, updated_at) " +
                    "VALUES (?, 'positions', 1, 100)",
                arrayOf<Any?>(account),
            )
        }
    }

    @Test
    fun `v7 rows move to v9 with every field intact a derived bookmark id and the single cursor owner`() {
        helper.createDatabase(TEST_DB, 7).use { old -> seedV7(old, cursorAccounts = listOf("acct-A")) }

        helper.runMigrationsAndValidate(TEST_DB, 9, true, *MdDatabase.MIGRATIONS).use { db ->
            // --- notes: same rows, every old column byte for byte. ---
            val readNotes = mutableListOf<OldNote>()
            db.query(
                "SELECT note_id, book_id, chapter_id, anchor, kind, selected_text, note, tint, chapter, " +
                    "created_at, updated_at, selector, quote_before, quote_after FROM md_note ORDER BY note_id",
            ).use { c ->
                while (c.moveToNext()) {
                    readNotes += OldNote(
                        noteId = c.getString(0), bookId = c.getString(1), chapterId = c.getString(2),
                        anchor = c.getString(3), kind = c.getString(4),
                        selectedText = if (c.isNull(5)) null else c.getString(5),
                        note = if (c.isNull(6)) null else c.getString(6),
                        tint = if (c.isNull(7)) null else c.getString(7),
                        chapter = if (c.isNull(8)) null else c.getString(8),
                        createdAt = c.getLong(9), updatedAt = c.getLong(10),
                        selector = if (c.isNull(11)) null else c.getString(11),
                        quoteBefore = if (c.isNull(12)) null else c.getString(12),
                        quoteAfter = if (c.isNull(13)) null else c.getString(13),
                    )
                }
            }
            assertEquals(oldNotes, readNotes)

            // New columns: wire_id NULL on every migrated row, chapter_path = ident, missing = NULL.
            db.query("SELECT note_id, wire_id, chapter_path, owner_account FROM md_note ORDER BY note_id").use { c ->
                while (c.moveToNext()) {
                    assertNull("migrated note ${c.getString(0)} must wait for its wire id", c.getString(1))
                    assertEquals("chapters/01.md", c.getString(2))
                    assertEquals("the single cursor account owns old notes", "acct-A", c.getString(3))
                }
            }

            // --- bookmarks: old columns intact, new id non-null/distinct, wire_id NULL. ---
            val readBookmarks = mutableListOf<Pair<OldBookmark, String>>()
            db.query(
                "SELECT book_id, chapter_id, anchor, created_at, text, chapter, selector, quote_before, " +
                    "quote_after, bookmark_id FROM md_bookmark ORDER BY bookmark_id",
            ).use { c ->
                while (c.moveToNext()) {
                    readBookmarks += OldBookmark(
                        bookId = c.getString(0), chapterId = c.getString(1), anchor = c.getString(2),
                        createdAt = c.getLong(3),
                        text = if (c.isNull(4)) null else c.getString(4),
                        chapter = if (c.isNull(5)) null else c.getString(5),
                        selector = if (c.isNull(6)) null else c.getString(6),
                        quoteBefore = if (c.isNull(7)) null else c.getString(7),
                        quoteAfter = if (c.isNull(8)) null else c.getString(8),
                    ) to c.getString(9)
                }
            }
            assertEquals(oldBookmarks.toSet(), readBookmarks.map { it.first }.toSet())
            val ids = readBookmarks.map { it.second }
            assertEquals(2, ids.size)
            assertTrue(ids.all { it.isNotBlank() })
            assertEquals(2, ids.toSet().size)
            for ((old, id) in readBookmarks) {
                assertEquals(bookmarkIdFor(old.bookId, old.chapterId, old.anchor), id)
            }

            db.query(
                "SELECT bookmark_id, wire_id, chapter_path, owner_account FROM md_bookmark ORDER BY bookmark_id",
            ).use { c ->
                while (c.moveToNext()) {
                    assertNull(c.getString(1))
                    val path = if (c.isNull(2)) null else c.getString(2)
                    val chapterId = readBookmarks.first { it.second == c.getString(0) }.first.chapterId
                    assertEquals(if (chapterId == "c1") "chapters/01.md" else null, path)
                    assertEquals("the single cursor account owns old bookmarks", "acct-A", c.getString(3))
                }
            }

            // --- no foreign key on either rebuilt table; the triple is a plain index. ---
            db.query("PRAGMA foreign_key_list(`md_note`)").use { c -> assertEquals(0, c.count) }
            db.query("PRAGMA foreign_key_list(`md_bookmark`)").use { c -> assertEquals(0, c.count) }
            var foundTripleIndex = false
            db.query("PRAGMA index_list(`md_bookmark`)").use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1)
                    val unique = c.getInt(2)
                    if (name == "index_md_bookmark_book_id_chapter_id_anchor") {
                        foundTripleIndex = true
                        assertEquals("the place index must not be unique", 0, unique)
                    }
                }
            }
            assertTrue(foundTripleIndex)
            db.query("PRAGMA index_info(`index_md_bookmark_book_id_chapter_id_anchor`)").use { c ->
                val columns = mutableListOf<String>()
                while (c.moveToNext()) columns += c.getString(2)
                assertEquals(listOf("book_id", "chapter_id", "anchor"), columns)
            }
            // Two ribbons may now share a place: insert a second row on the first triple.
            val first = oldBookmarks.first()
            db.execSQL(
                "INSERT INTO md_bookmark (book_id, chapter_id, anchor, created_at, bookmark_id) " +
                    "VALUES (?, ?, ?, ?, 'b_second')",
                arrayOf<Any?>(first.bookId, first.chapterId, first.anchor, 9_000L),
            )
            db.query(
                "SELECT COUNT(*) FROM md_bookmark WHERE book_id = 'b1' AND chapter_id = 'c1' AND anchor = 'b:2:0.5'",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(2, c.getInt(0))
            }

            // --- the three annotation sync tables exist and start empty. ---
            listOf("md_annotation_sync", "md_annotation_cursor", "md_annotation_work").forEach { table ->
                db.query("SELECT COUNT(*) FROM $table").use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("$table should start empty", 0, c.getInt(0))
                }
            }
            // Other tables' rows are untouched.
            db.query("SELECT COUNT(*) FROM md_chapter").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
            db.query("SELECT title FROM md_book WHERE book_id = 'b1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("A book", c.getString(0))
            }
        }
    }

    @Test
    fun `a second migration of the same old rows derives the same bookmark ids`() {
        helper.createDatabase(TEST_DB_SECOND, 7).use { old -> seedV7(old) }
        helper.runMigrationsAndValidate(TEST_DB_SECOND, 9, true, *MdDatabase.MIGRATIONS).use { db ->
            db.query(
                "SELECT bookmark_id FROM md_bookmark WHERE book_id = 'b1' ORDER BY chapter_id, anchor",
            ).use { c ->
                val ids = mutableListOf<String>()
                while (c.moveToNext()) ids += c.getString(0)
                assertEquals(
                    listOf(
                        bookmarkIdFor("b1", "c1", "b:2:0.5"),
                        bookmarkIdFor("b1", "c_missing", "r:40:44"),
                    ),
                    ids,
                )
            }
        }
    }

    @Test
    fun `the migrated rows get their wire ids on first need without moving any primary key`() {
        helper.createDatabase(TEST_DB, 7).use { old -> seedV7(old, cursorAccounts = listOf("acct-A")) }

        val idsBefore = mutableListOf<String>()
        val noteIdsBefore = mutableListOf<String>()
        helper.runMigrationsAndValidate(TEST_DB, 9, true, *MdDatabase.MIGRATIONS).use { db ->
            db.query("SELECT bookmark_id FROM md_bookmark ORDER BY bookmark_id").use { c ->
                while (c.moveToNext()) idsBefore += c.getString(0)
            }
            db.query("SELECT note_id FROM md_note ORDER BY note_id").use { c ->
                while (c.moveToNext()) noteIdsBefore += c.getString(0)
            }
        }

        // Open the migrated database through Room, the way the app does, and
        // let the repository assign the missing protocol identities.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val room = Room.databaseBuilder(context, MdDatabase::class.java, TEST_DB)
            .addMigrations(*MdDatabase.MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            runBlocking {
                val repo = MdAnnotationRepository(room, deviceKey = { "device-a" })
                val assigned = repo.assignMissingWireIds()
                assertEquals(4, assigned)

                val notes = room.notes().list("b1").sortedBy { it.noteId }
                val bookmarks = room.bookmarks().list("b1").sortedBy { it.bookmarkId }
                assertEquals(noteIdsBefore, notes.map { it.noteId })
                assertEquals(idsBefore, bookmarks.map { it.bookmarkId })

                val noteWireIds = notes.map { it.wireId }
                val bookmarkWireIds = bookmarks.map { it.wireId }
                assertTrue(noteWireIds.all { it != null && MdWireId.usable(it) })
                assertTrue(bookmarkWireIds.all { it != null && MdWireId.usable(it) })
                assertEquals(4, (noteWireIds + bookmarkWireIds).toSet().size)
                assertTrue((noteWireIds + bookmarkWireIds).all { it!!.startsWith("md1-") })
                assertTrue((noteWireIds + bookmarkWireIds).all { it!!.toByteArray(Charsets.UTF_8).size <= 64 })

                notes.forEach { note ->
                    assertEquals(MdWireId.forNote("device-a", note.noteId), note.wireId)
                    assertEquals("wire id assignment leaves ownership alone", "acct-A", note.ownerAccount)
                }
                bookmarks.forEach { bookmark ->
                    assertEquals(
                        MdWireId.forBookmark("device-a", bookmark.bookId, bookmark.chapterId, bookmark.anchor),
                        bookmark.wireId,
                    )
                    assertEquals("wire id assignment leaves ownership alone", "acct-A", bookmark.ownerAccount)
                }

                // Second pass writes nothing and changes nothing.
                assertEquals(0, repo.assignMissingWireIds())
                assertEquals(noteIdsBefore, room.notes().list("b1").map { it.noteId }.sorted())
                assertEquals(idsBefore, room.bookmarks().list("b1").map { it.bookmarkId }.sorted())

                // A different device key cannot rewrite what was already assigned.
                val other = MdAnnotationRepository(room, deviceKey = { "device-b" })
                assertEquals(0, other.assignMissingWireIds())
                assertNotEquals(
                    MdWireId.forNote("device-b", notes.first().noteId),
                    room.notes().get(notes.first().noteId)?.wireId,
                )
                assertNotNull(bookmarks.first { it.chapterId == "c1" }.chapterPath)
                assertNull(bookmarks.first { it.chapterId == "c_missing" }.chapterPath)
            }
        } finally {
            room.close()
        }
    }

    @Test
    fun `v8 to v9 alone adds ownership and backfills it from the one cursor`() {
        helper.createDatabase(TEST_DB_V8, 8).use { old -> seedV8(old, cursorAccounts = listOf("acct-A")) }

        helper.runMigrationsAndValidate(TEST_DB_V8, 9, true, *MdDatabase.MIGRATIONS).use { db ->
            db.query("SELECT note_id, selected_text, wire_id, owner_account FROM md_note").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("n_v8", c.getString(0))
                assertEquals("passage v8", c.getString(1))
                assertEquals("md1-old-wire", c.getString(2))
                assertEquals("acct-A", c.getString(3))
                assertEquals(1, c.count)
            }
            db.query("SELECT bookmark_id, text, wire_id, owner_account FROM md_bookmark").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("b_v8", c.getString(0))
                assertEquals("ribbon v8", c.getString(1))
                assertEquals("md1-old-ribbon", c.getString(2))
                assertEquals("acct-A", c.getString(3))
                assertEquals(1, c.count)
            }
            // The position cursor is only read, never changed.
            db.query("SELECT account_key FROM md_sync_cursor").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("acct-A", c.getString(0))
                assertEquals(1, c.count)
            }
        }
    }

    @Test
    fun `v8 to v9 leaves ownership null with no cursor`() {
        helper.createDatabase(TEST_DB_V8_NONE, 8).use { old -> seedV8(old, cursorAccounts = emptyList()) }

        helper.runMigrationsAndValidate(TEST_DB_V8_NONE, 9, true, *MdDatabase.MIGRATIONS).use { db ->
            db.query("SELECT owner_account FROM md_note").use { c ->
                assertTrue(c.moveToFirst())
                assertTrue("no cursor means no guessed owner", c.isNull(0))
            }
            db.query("SELECT owner_account FROM md_bookmark").use { c ->
                assertTrue(c.moveToFirst())
                assertTrue(c.isNull(0))
            }
        }
    }

    @Test
    fun `v8 to v9 leaves ownership null when the cursor names several accounts`() {
        helper.createDatabase(TEST_DB_V8_MULTI, 8).use { old ->
            seedV8(old, cursorAccounts = listOf("acct-A", "acct-B"))
        }

        helper.runMigrationsAndValidate(TEST_DB_V8_MULTI, 9, true, *MdDatabase.MIGRATIONS).use { db ->
            db.query("SELECT owner_account FROM md_note").use { c ->
                assertTrue(c.moveToFirst())
                assertTrue("ambiguous cursors do not guess", c.isNull(0))
            }
            db.query("SELECT owner_account FROM md_bookmark").use { c ->
                assertTrue(c.moveToFirst())
                assertTrue(c.isNull(0))
            }
        }
    }

    @Test
    fun `colliding derived ids get deterministic suffixes in row order`() {
        assertEquals(
            listOf("b_same", "b_same-2", "b_same-2-2"),
            disambiguateBookmarkIds(listOf("b_same", "b_same", "b_same-2")),
        )
        assertEquals(
            listOf("b_a", "b_b", "b_c"),
            disambiguateBookmarkIds(listOf("b_a", "b_b", "b_c")),
        )
        assertFalse(disambiguateBookmarkIds(listOf("b_a")).isEmpty())
    }

    private companion object {
        const val TEST_DB = "mdbooks-v8-migration-test.db"
        const val TEST_DB_SECOND = "mdbooks-v8-migration-test-2.db"
        const val TEST_DB_V8 = "mdbooks-v9-from-v8-test.db"
        const val TEST_DB_V8_NONE = "mdbooks-v9-from-v8-none-test.db"
        const val TEST_DB_V8_MULTI = "mdbooks-v9-from-v8-multi-test.db"
    }
}
