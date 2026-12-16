package com.chmouel.liseur.data.markdown

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Independent database for the fork's Markdown reader.
 *
 * Kept apart from `liseur.db` for the same reason as `QuoteDatabase`: the
 * schema is ours, starts at version 1, and evolves without touching upstream
 * migrations. Nothing here is backed up or synced by upstream code unless we
 * explicitly add it.
 */
@Database(
    entities = [
        MdBook::class,
        MdChapter::class,
        MdAsset::class,
        MdProgress::class,
        MdBookmark::class,
        MdNote::class,
        // FORK(gjianbo/liseur): the explanations already paid for. Derived from a
        // book like every other table here, so it cascades when the book goes and
        // is never backed up or synced.
        MdExplainAnswer::class,
        // FORK(gjianbo/liseur): Markdown sync state. Its own tables rather than
        // columns on the ones above, because they are per account and the books
        // are not — signing an account out must not touch the library.
        MdSyncCursor::class,
        MdSyncEvent::class,
        MdSyncSeed::class,
        MdSyncPushed::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class MdDatabase : RoomDatabase() {
    abstract fun books(): MdBookDao
    abstract fun chapters(): MdChapterDao
    abstract fun assets(): MdAssetDao
    abstract fun notes(): MdNoteDao
    abstract fun progress(): MdProgressDao
    abstract fun bookmarks(): MdBookmarkDao
    abstract fun explainAnswers(): MdExplainAnswerDao
    abstract fun sync(): MdSyncDao

    companion object {
        const val NAME = "mdbooks.db"

        /**
         * Bookmarks learned what they mark.
         *
         * Before this a ribbon was a hash of the selected text and nothing else:
         * enough to toggle, not enough to list or to scroll back to. Both columns
         * are nullable, so a ribbon placed before the change still opens its
         * chapter — it just cannot say what it marked.
         */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE md_bookmark ADD COLUMN text TEXT")
                db.execSQL("ALTER TABLE md_bookmark ADD COLUMN chapter TEXT")
            }
        }

        /**
         * Every mark learned where it sits in words.
         *
         * The anchor a mark carries is a character offset into the chapter as
         * it was rendered, so it moves when the chapter is rendered again. The
         * block selector and the words around the passage are what let it be
         * found after that (ADR 83). All ten columns are nullable and
         * nothing is backfilled: a mark made before this keeps resolving on
         * its offset, and inventing a quote for it here would pin it to the
         * layout of the moment it was migrated.
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE md_note ADD COLUMN selector TEXT")
                db.execSQL("ALTER TABLE md_note ADD COLUMN quote_before TEXT")
                db.execSQL("ALTER TABLE md_note ADD COLUMN quote_after TEXT")
                db.execSQL("ALTER TABLE md_bookmark ADD COLUMN selector TEXT")
                db.execSQL("ALTER TABLE md_bookmark ADD COLUMN quote_before TEXT")
                db.execSQL("ALTER TABLE md_bookmark ADD COLUMN quote_after TEXT")
                db.execSQL("ALTER TABLE md_progress ADD COLUMN selector TEXT")
                db.execSQL("ALTER TABLE md_progress ADD COLUMN quote_before TEXT")
                db.execSQL("ALTER TABLE md_progress ADD COLUMN quote_highlight TEXT")
                db.execSQL("ALTER TABLE md_progress ADD COLUMN quote_after TEXT")
            }
        }

        /**
         * Every step this database has taken.
         *
         * A list rather than one argument at the builder, so a migration test
         * can run the same steps the app runs instead of a copy of them.
         */
        /**
         * A book learned the digest of the tree it came from.
         *
         * Null on every existing row and nothing is backfilled: the value is
         * computed from the source tree that is already on disk, so a book
         * without one can be filled in the first time it is exported rather
         * than by a migration that reads the whole library at upgrade time.
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE md_book ADD COLUMN source_fingerprint TEXT")
            }
        }

        /**
         * Markdown sync learned where it got to and what it still owes.
         *
         * Three new tables, no column added to an existing one: the library is
         * per device and these are per account, and a migration that mixed the
         * two would have to guess which account an existing book belongs to.
         * Empty on upgrade, which is exactly right — an account that has never
         * synced has no cursor, and the first pass starts from `/v1/heads`.
         */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_sync_cursor` (" +
                        "`account_key` TEXT NOT NULL, `stream` TEXT NOT NULL, " +
                        "`seq` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`account_key`, `stream`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_sync_event` (" +
                        "`account_key` TEXT NOT NULL, `stream` TEXT NOT NULL, " +
                        "`seq` INTEGER NOT NULL, `work_id` TEXT NOT NULL, " +
                        "`op_id` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                        "`payload` TEXT NOT NULL, `reason` TEXT NOT NULL, " +
                        "`received_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`account_key`, `stream`, `seq`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_md_sync_event_account_key_stream_work_id` " +
                        "ON `md_sync_event` (`account_key`, `stream`, `work_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_md_sync_event_account_key_received_at` " +
                        "ON `md_sync_event` (`account_key`, `received_at`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_sync_seed` (" +
                        "`account_key` TEXT NOT NULL, `work_id` TEXT NOT NULL, " +
                        "`reason` TEXT NOT NULL, `requested_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`account_key`, `work_id`))",
                )
            }
        }

        /**
         * What this device has already said, so a quiet run sends nothing.
         *
         * One more table, no column touched: the revision of a book's position
         * that the server accepted. Without it every run would re-send every
         * Markdown book's position — which the server would call a duplicate,
         * so it is waste rather than damage, and the kind of waste that grows
         * with the shelf.
         */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_sync_pushed` (" +
                        "`account_key` TEXT NOT NULL, `book_id` TEXT NOT NULL, " +
                        "`revision` INTEGER NOT NULL, `pushed_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`account_key`, `book_id`))",
                )
            }
        }

        /**
         * Explanations the reader already paid for.
         *
         * One new table, nothing touched: it starts empty, because a book
         * explained before this upgrade simply gets explained again the first
         * time its passage is reopened, which is what it would have done anyway.
         */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_explain_answer` (" +
                        "`book_id` TEXT NOT NULL, `chapter_id` TEXT NOT NULL, " +
                        "`answer_key` TEXT NOT NULL, `selection` TEXT NOT NULL, " +
                        "`answer` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`book_id`, `chapter_id`, `answer_key`), " +
                        "FOREIGN KEY(`book_id`) REFERENCES `md_book`(`book_id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_md_explain_answer_book_id` " +
                        "ON `md_explain_answer` (`book_id`)",
                )
            }
        }

        internal val MIGRATIONS = arrayOf(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
        )

        fun create(context: Context): MdDatabase =
            Room.databaseBuilder(context.applicationContext, MdDatabase::class.java, NAME)
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
