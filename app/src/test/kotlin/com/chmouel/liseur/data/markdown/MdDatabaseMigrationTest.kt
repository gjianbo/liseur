package com.chmouel.liseur.data.markdown

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What happens to a library already on the phone when the anchors arrive.
 *
 * The new columns are nullable and nothing is backfilled (ADR 83): a mark made
 * before them keeps its offset and resolves on it, and the reader falls back to
 * a text search when that offset has moved. So the only thing this must prove
 * is that the old rows are still there and still readable.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        MdDatabase::class.java,
    )

    private fun book(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO md_book (book_id, title, author, source, root_path, chapter_count, imported_at) " +
                "VALUES ('b1', 'A book', '', 'ZIP', '/tmp/b1', 1, 1000)",
        )
    }

    @Test
    fun `a mark written before the anchors keeps its passage and gains empty ones`() {
        helper.createDatabase(TEST_DB, 2).use { old ->
            book(old)
            old.execSQL(
                "INSERT INTO md_note (note_id, book_id, chapter_id, anchor, kind, selected_text, note, tint, chapter, created_at, updated_at) " +
                    "VALUES ('n1', 'b1', 'c1', 'r:10:20', 'HIGHLIGHT', 'the passage', NULL, 'YELLOW', 'One', 1000, 1000)",
            )
            old.execSQL(
                "INSERT INTO md_bookmark (book_id, chapter_id, anchor, created_at, text, chapter) " +
                    "VALUES ('b1', 'c1', 'r:40:44', 2000, 'a ribbon', 'One')",
            )
            old.execSQL(
                "INSERT INTO md_progress (book_id, chapter_id, anchor, updated_at) " +
                    "VALUES ('b1', 'c1', 'b:2:0.5', 3000)",
            )
        }

        helper.runMigrationsAndValidate(TEST_DB, 3, true, *MdDatabase.MIGRATIONS).use { db ->
            db.query(
                "SELECT anchor, selected_text, selector, quote_before, quote_after FROM md_note WHERE note_id = 'n1'",
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals("r:10:20", it.getString(0))
                assertEquals("the passage", it.getString(1))
                assertNull(it.getString(2))
                assertNull(it.getString(3))
                assertNull(it.getString(4))
            }
            db.query("SELECT text, selector, quote_before, quote_after FROM md_bookmark").use {
                assertTrue(it.moveToFirst())
                assertEquals("a ribbon", it.getString(0))
                assertNull(it.getString(1))
            }
            db.query("SELECT anchor, selector, quote_highlight FROM md_progress").use {
                assertTrue(it.moveToFirst())
                assertEquals("b:2:0.5", it.getString(0))
                assertNull(it.getString(1))
                assertNull(it.getString(2))
            }
        }
    }

    @Test
    fun `a mark written after the anchors keeps all four`() {
        helper.createDatabase(TEST_DB, 2).use { old -> book(old) }

        helper.runMigrationsAndValidate(TEST_DB, 3, true, *MdDatabase.MIGRATIONS).use { db ->
            db.execSQL(
                "INSERT INTO md_note (note_id, book_id, chapter_id, anchor, kind, selected_text, note, tint, chapter, created_at, updated_at, selector, quote_before, quote_after) " +
                    "VALUES ('n2', 'b1', 'c1', 'r:10:20', 'NOTE', 'the passage', 'a thought', 'YELLOW', 'One', 1000, 1000, 'body > p:nth-of-type(3)', 'before it', 'after it')",
            )
            db.query("SELECT selector, quote_before, quote_after FROM md_note WHERE note_id = 'n2'").use {
                assertTrue(it.moveToFirst())
                assertEquals("body > p:nth-of-type(3)", it.getString(0))
                assertEquals("before it", it.getString(1))
                assertEquals("after it", it.getString(2))
            }
        }
    }

    @Test
    fun `a position written after the anchors carries the word it sits on`() {
        helper.createDatabase(TEST_DB, 2).use { old -> book(old) }

        helper.runMigrationsAndValidate(TEST_DB, 3, true, *MdDatabase.MIGRATIONS).use { db ->
            db.execSQL(
                "INSERT INTO md_progress (book_id, chapter_id, anchor, updated_at, selector, quote_before, quote_highlight, quote_after) " +
                    "VALUES ('b1', 'c1', 'b:2:0.5', 3000, 'body > p:nth-of-type(7)', 'before', 'word', 'after')",
            )
            db.query("SELECT quote_highlight, quote_before, quote_after FROM md_progress").use {
                assertTrue(it.moveToFirst())
                assertEquals("word", it.getString(0))
                assertEquals("before", it.getString(1))
                assertEquals("after", it.getString(2))
            }
        }
    }

    /**
     * The upgrade that brings Markdown sync state.
     *
     * Three new tables and no column on an existing one: the library is per
     * device, the sync state is per account, and a migration that mixed them
     * would have to guess which account an existing book belongs to. So the
     * only things to prove are that the books are untouched and that an account
     * with no history finds no cursor — the first pass must start from
     * `/v1/heads`, not from a row this migration invented.
     */
    @Test
    fun `the sync tables arrive empty and leave the library alone`() {
        helper.createDatabase(TEST_DB, 4).use { old ->
            book(old)
            old.execSQL(
                "INSERT INTO md_chapter (chapter_id, book_id, order_sort, ident, title, level, markdown, html, anchor) " +
                    "VALUES ('c1', 'b1', 0, 'a.md', 'One', 0, '# One', '<h1>One</h1>', 'a1')",
            )
        }

        helper.runMigrationsAndValidate(TEST_DB, 6, true, *MdDatabase.MIGRATIONS).use { db ->
            db.query("SELECT title FROM md_book WHERE book_id = 'b1'").use {
                assertTrue(it.moveToFirst())
                assertEquals("A book", it.getString(0))
            }
            db.query("SELECT COUNT(*) FROM md_chapter").use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
            }
            listOf(
                "md_sync_cursor", "md_sync_event", "md_sync_seed", "md_sync_pushed",
            ).forEach { table ->
                db.query("SELECT COUNT(*) FROM $table").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("$table should start empty", 0, it.getInt(0))
                }
            }
        }
    }

    /**
     * The upgrade that brings the answer cache.
     *
     * One new table and nothing touched. It starts empty on purpose: a passage
     * explained before this upgrade is explained again the first time it is
     * reopened, which is what the reader would have got anyway.
     */
    @Test
    fun `the answer cache arrives empty and keeps the library`() {
        helper.createDatabase(TEST_DB, 6).use { old -> book(old) }

        helper.runMigrationsAndValidate(TEST_DB, 7, true, *MdDatabase.MIGRATIONS).use { db ->
            db.query("SELECT title FROM md_book WHERE book_id = 'b1'").use {
                assertTrue(it.moveToFirst())
                assertEquals("A book", it.getString(0))
            }
            db.query("SELECT COUNT(*) FROM md_explain_answer").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
    }

    @Test
    fun `position confirmations survive the upgrade and old cursors owe a rebuild`() {
        helper.createDatabase(TEST_DB, 9).use { old ->
            book(old)
            old.execSQL("INSERT INTO md_progress (book_id, chapter_id, updated_at) VALUES ('b1', 'c1', 3000)")
            old.execSQL("INSERT INTO md_sync_pushed VALUES ('acct', 'b1', 3000, 4000), ('acct', 'b2', 0, 4000)")
            old.execSQL("INSERT INTO md_sync_cursor VALUES ('acct', 'positions', 5, 4000)")
        }

        helper.runMigrationsAndValidate(TEST_DB, 12, true, *MdDatabase.MIGRATIONS).use { db ->
            db.query("SELECT origin, chapter_fraction FROM md_progress WHERE book_id = 'b1'").use {
                assertTrue(it.moveToFirst())
                assertEquals(MdProgress.ORIGIN_PAGE_TURN, it.getString(0))
                assertTrue(it.isNull(1))
            }
            db.query("SELECT revision, state FROM md_sync_pushed ORDER BY book_id").use {
                assertTrue(it.moveToFirst())
                assertEquals(3000L, it.getLong(0))
                assertEquals("confirmed", it.getString(1))
                assertTrue(it.moveToNext())
                assertEquals("seeded", it.getString(1))
            }
            db.query("SELECT COUNT(*) FROM md_sync_baseline WHERE account_key = 'acct'").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.query("SELECT requested_at FROM md_catalog_rescan WHERE account_key = 'acct'").use {
                assertTrue(it.moveToFirst())
                assertEquals(0L, it.getLong(0))
            }
            db.query("SELECT COUNT(*) FROM md_sync_status").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
    }

    private companion object {
        const val TEST_DB = "mdbooks-migration-test.db"
    }
}
