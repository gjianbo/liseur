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
        // FORK(gjianbo/liseur): accounts whose progress baseline was rebuilt.
        MdSyncBaseline::class,
        MdDownloadCandidate::class,
        MdCatalogRescan::class,
        MdSyncStatus::class,
        // FORK(gjianbo/liseur): Markdown annotation sync state, per account,
        // beside the marks it tracks. No foreign keys: a deleted mark's sync
        // row outlives it as tombstone memory and a removed download keeps
        // both until the same edition comes back.
        MdAnnotationSync::class,
        MdAnnotationCursor::class,
        MdAnnotationWork::class,
    ],
    version = 12,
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
    abstract fun annotationSync(): MdAnnotationDao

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

        /**
         * Marks learn a protocol identity and stop cascading with the book.
         *
         * Removing a Markdown book's download must keep its highlights, notes
         * and ribbons — they come back when the same edition is downloaded
         * again — so `md_note` and `md_bookmark` lose their foreign key to
         * `md_book`, which can only be done by rebuilding both tables.
         *
         * `md_bookmark` also changes its primary key from the triple
         * `(book_id, chapter_id, anchor)` to a local row id, `bookmark_id`:
         * two devices that bookmark the same passage independently must be
         * able to keep two rows. The id is derived here in Kotlin from the
         * old triple (`b_` + 16 hex digits of its sha256, suffixed `-2`,
         * `-3`… on the theoretical collision, in rowid order so a second run
         * on the same data gives the same ids); the triple becomes a plain
         * index. The protocol identity (`wire_id`) is left NULL on every row
         * — the migration has no device key — and is assigned later, once,
         * without touching either primary key. `chapter_path` is backfilled
         * from the chapter's original path (`ident`); a mark whose chapter is
         * no longer here keeps NULL rather than a guess.
         *
         * Three account-keyed sync tables arrive empty, like the M2 ones:
         * an account that never synced annotations has no cursor.
         */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // --- md_note: same rows, no FK, two new nullable columns. ---
                db.execSQL(
                    "CREATE TABLE `md_note_new` (" +
                        "`note_id` TEXT NOT NULL, `book_id` TEXT NOT NULL, " +
                        "`chapter_id` TEXT NOT NULL, `anchor` TEXT NOT NULL, " +
                        "`kind` TEXT NOT NULL, `selected_text` TEXT, `note` TEXT, " +
                        "`tint` TEXT, `chapter` TEXT, `created_at` INTEGER NOT NULL, " +
                        "`updated_at` INTEGER NOT NULL, `selector` TEXT, " +
                        "`quote_before` TEXT, `quote_after` TEXT, `wire_id` TEXT, " +
                        "`chapter_path` TEXT, PRIMARY KEY(`note_id`))",
                )
                db.execSQL(
                    "INSERT INTO `md_note_new` (`note_id`, `book_id`, `chapter_id`, " +
                        "`anchor`, `kind`, `selected_text`, `note`, `tint`, `chapter`, " +
                        "`created_at`, `updated_at`, `selector`, `quote_before`, `quote_after`) " +
                        "SELECT `note_id`, `book_id`, `chapter_id`, `anchor`, `kind`, " +
                        "`selected_text`, `note`, `tint`, `chapter`, `created_at`, " +
                        "`updated_at`, `selector`, `quote_before`, `quote_after` FROM `md_note`",
                )
                db.execSQL("DROP TABLE `md_note`")
                db.execSQL("ALTER TABLE `md_note_new` RENAME TO `md_note`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_md_note_book_id` ON `md_note` (`book_id`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_md_note_book_id_chapter_id` " +
                        "ON `md_note` (`book_id`, `chapter_id`)",
                )
                db.execSQL(
                    "UPDATE `md_note` SET `chapter_path` = (" +
                        "SELECT `ident` FROM `md_chapter` WHERE " +
                        "`md_chapter`.`chapter_id` = `md_note`.`chapter_id` AND " +
                        "`md_chapter`.`book_id` = `md_note`.`book_id`)",
                )

                // --- md_bookmark: rows read first, new id derived in Kotlin. ---
                val legacy = mutableListOf<LegacyBookmark>()
                db.query(
                    "SELECT `book_id`, `chapter_id`, `anchor`, `created_at`, `text`, " +
                        "`chapter`, `selector`, `quote_before`, `quote_after` " +
                        "FROM `md_bookmark` ORDER BY rowid",
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        legacy += LegacyBookmark(
                            bookId = cursor.getString(0),
                            chapterId = cursor.getString(1),
                            anchor = cursor.getString(2),
                            createdAt = cursor.getLong(3),
                            text = if (cursor.isNull(4)) null else cursor.getString(4),
                            chapter = if (cursor.isNull(5)) null else cursor.getString(5),
                            selector = if (cursor.isNull(6)) null else cursor.getString(6),
                            quoteBefore = if (cursor.isNull(7)) null else cursor.getString(7),
                            quoteAfter = if (cursor.isNull(8)) null else cursor.getString(8),
                        )
                    }
                }
                val ids = disambiguateBookmarkIds(
                    legacy.map { bookmarkIdFor(it.bookId, it.chapterId, it.anchor) },
                )
                db.execSQL(
                    "CREATE TABLE `md_bookmark_new` (" +
                        "`book_id` TEXT NOT NULL, `chapter_id` TEXT NOT NULL, " +
                        "`anchor` TEXT NOT NULL, `created_at` INTEGER NOT NULL, " +
                        "`text` TEXT, `chapter` TEXT, `selector` TEXT, " +
                        "`quote_before` TEXT, `quote_after` TEXT, `wire_id` TEXT, " +
                        "`chapter_path` TEXT, `bookmark_id` TEXT NOT NULL, " +
                        "PRIMARY KEY(`bookmark_id`))",
                )
                legacy.forEachIndexed { index, row ->
                    db.execSQL(
                        "INSERT INTO `md_bookmark_new` (`book_id`, `chapter_id`, `anchor`, " +
                            "`created_at`, `text`, `chapter`, `selector`, `quote_before`, " +
                            "`quote_after`, `wire_id`, `chapter_path`, `bookmark_id`) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?)",
                        arrayOf<Any?>(
                            row.bookId, row.chapterId, row.anchor, row.createdAt, row.text,
                            row.chapter, row.selector, row.quoteBefore, row.quoteAfter, ids[index],
                        ),
                    )
                }
                db.execSQL("DROP TABLE `md_bookmark`")
                db.execSQL("ALTER TABLE `md_bookmark_new` RENAME TO `md_bookmark`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_md_bookmark_book_id_chapter_id_anchor` " +
                        "ON `md_bookmark` (`book_id`, `chapter_id`, `anchor`)",
                )
                db.execSQL(
                    "UPDATE `md_bookmark` SET `chapter_path` = (" +
                        "SELECT `ident` FROM `md_chapter` WHERE " +
                        "`md_chapter`.`chapter_id` = `md_bookmark`.`chapter_id` AND " +
                        "`md_chapter`.`book_id` = `md_bookmark`.`book_id`)",
                )

                // --- Annotation sync state: three empty account-keyed tables. ---
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_annotation_sync` (" +
                        "`account_key` TEXT NOT NULL, `wire_id` TEXT NOT NULL, " +
                        "`book_id` TEXT NOT NULL, `work_id` TEXT NOT NULL, " +
                        "`rev` INTEGER NOT NULL, `seq` INTEGER NOT NULL, " +
                        "`acked_fingerprint` TEXT, `pending_kind` TEXT, " +
                        "`pending_json` TEXT, `pending_rev` INTEGER NOT NULL, " +
                        "`pending_fingerprint` TEXT, `rejected_fingerprint` TEXT, " +
                        "`retry_not_before` INTEGER NOT NULL, " +
                        "`updated_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`account_key`, `wire_id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_annotation_cursor` (" +
                        "`account_key` TEXT NOT NULL, `high_water` INTEGER NOT NULL, " +
                        "`next_since` INTEGER NOT NULL, " +
                        "`reconciled_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`account_key`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_annotation_work` (" +
                        "`account_key` TEXT NOT NULL, `work_id` TEXT NOT NULL, " +
                        "`reconciled_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`account_key`, `work_id`))",
                )
            }
        }

        /**
         * Marks learn which liseur-sync account they belong to (F2, U-7).
         *
         * Two nullable columns only — no table is rebuilt and no existing
         * value is touched. Rows that predate the column are attributed to
         * the one account the position cursor knows about, when there is
         * exactly one; with no cursor or several accounts the migration does
         * not guess and leaves them unowned (NULL), to be claimed by the
         * first account that actually pushes them.
         */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `md_note` ADD COLUMN `owner_account` TEXT")
                db.execSQL("ALTER TABLE `md_bookmark` ADD COLUMN `owner_account` TEXT")
                val accounts = mutableListOf<String>()
                db.query(
                    "SELECT DISTINCT `account_key` FROM `md_sync_cursor` WHERE `account_key` <> ''",
                ).use { cursor ->
                    while (cursor.moveToNext()) accounts += cursor.getString(0)
                }
                if (accounts.size == 1) {
                    val owner = accounts.single()
                    db.execSQL("UPDATE `md_note` SET `owner_account` = ?", arrayOf<Any?>(owner))
                    db.execSQL("UPDATE `md_bookmark` SET `owner_account` = ?", arrayOf<Any?>(owner))
                }
            }
        }

        /**
         * Positions remember their source, push records remember what the
         * server answered, and accounts remember a rebuilt baseline.
         *
         * Existing positions are page turns written by this device; existing
         * push rows are confirmations (or the old revision-0 "seeded" marker),
         * and existing synced accounts deliberately get no baseline row: they
         * are exactly the accounts owed one backfill rebuild.
         */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `md_progress` ADD COLUMN `origin` TEXT NOT NULL DEFAULT 'page_turn'",
                )
                db.execSQL(
                    "ALTER TABLE `md_sync_pushed` ADD COLUMN `op_id` TEXT NOT NULL DEFAULT ''",
                )
                db.execSQL(
                    "ALTER TABLE `md_sync_pushed` ADD COLUMN `state` TEXT NOT NULL DEFAULT 'confirmed'",
                )
                db.execSQL(
                    "UPDATE `md_sync_pushed` SET `state` = 'seeded' WHERE `revision` = 0",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_sync_baseline` (" +
                        "`account_key` TEXT NOT NULL, `rebuilt_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`account_key`))",
                )
            }
        }

        /**
         * Download candidates become durable, and every account that already
         * has a Markdown cursor is owed one full catalog walk so candidates
         * lost by the in-memory version are found again.
         */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_download_candidate` (" +
                        "`account_key` TEXT NOT NULL, `remote_id` TEXT NOT NULL, " +
                        "`sha256` TEXT, `size_bytes` INTEGER, `updated_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`account_key`, `remote_id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_catalog_rescan` (" +
                        "`account_key` TEXT NOT NULL, `requested_at` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`account_key`))",
                )
                db.execSQL(
                    "INSERT OR IGNORE INTO `md_catalog_rescan` (`account_key`, `requested_at`) " +
                        "SELECT DISTINCT `account_key`, 0 FROM `md_sync_cursor` WHERE `account_key` <> ''",
                )
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `md_book` ADD COLUMN `bundle_sha256` TEXT")
                db.execSQL("ALTER TABLE `md_progress` ADD COLUMN `chapter_fraction` REAL")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `md_sync_status` (" +
                        "`account_key` TEXT NOT NULL, `work_id` TEXT NOT NULL, `book_id` TEXT NOT NULL, `seq` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`account_key`, `work_id`))",
                )
                // Recover statuses that could have been discarded by the old page-turn clock.
                db.execSQL("DELETE FROM `md_sync_baseline`")
            }
        }

        internal val MIGRATIONS = arrayOf(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
            MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12,
        )

        fun create(context: Context): MdDatabase =
            Room.databaseBuilder(context.applicationContext, MdDatabase::class.java, NAME)
                .addMigrations(*MIGRATIONS)
                .build()
    }
}

/** One row of `md_bookmark` as v7 stored it, read before the rebuild drops the table. */
private data class LegacyBookmark(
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

/**
 * A deterministic local primary key per old bookmark triple.
 *
 * The first row with a given hash keeps it; later ones get `-2`, `-3`…
 * appended (and if that suffixed value is itself already taken, the loop keeps
 * counting). Given the same rows in the same order — `ORDER BY rowid` — the
 * result is always the same, which is what lets a migration be retried.
 */
internal fun disambiguateBookmarkIds(baseIds: List<String>): List<String> {
    val used = HashSet<String>()
    return baseIds.map { base ->
        var candidate = base
        var suffix = 2
        while (!used.add(candidate)) {
            candidate = "$base-${suffix++}"
        }
        candidate
    }
}
