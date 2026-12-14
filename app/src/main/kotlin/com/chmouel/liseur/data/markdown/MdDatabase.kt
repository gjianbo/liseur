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
    ],
    version = 3,
    exportSchema = true,
)
abstract class MdDatabase : RoomDatabase() {
    abstract fun books(): MdBookDao
    abstract fun chapters(): MdChapterDao
    abstract fun assets(): MdAssetDao
    abstract fun notes(): MdNoteDao
    abstract fun progress(): MdProgressDao
    abstract fun bookmarks(): MdBookmarkDao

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
         * found after that (ADR 83). All seven columns are nullable and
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
        internal val MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3)

        fun create(context: Context): MdDatabase =
            Room.databaseBuilder(context.applicationContext, MdDatabase::class.java, NAME)
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
