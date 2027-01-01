// FORK(gjianbo/liseur): independent Room database for the native PDF reader.
package com.chmouel.liseur.data.pdf

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "pdf_book")
data class PdfBookEntity(
    @PrimaryKey @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "file_path") val filePath: String,
    val title: String,
    val author: String?,
    @ColumnInfo(name = "page_count") val pageCount: Int,
    @ColumnInfo(name = "cover_path") val coverPath: String?,
    /** JSON array of [PdfOutlineEntry]; "[]" when the file has none. */
    @ColumnInfo(name = "outline_json") val outlineJson: String,
    @ColumnInfo(name = "outline_parsed") val outlineParsed: Boolean,
    @ColumnInfo(name = "imported_at") val importedAt: Long,
)

@Entity(tableName = "pdf_progress")
data class PdfProgressEntity(
    @PrimaryKey @ColumnInfo(name = "book_id") val bookId: String,
    val page: Int,
    @ColumnInfo(name = "offset_fraction") val offsetFraction: Double,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(tableName = "pdf_bookmark")
data class PdfBookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "book_id") val bookId: String,
    val page: Int,
    @ColumnInfo(name = "offset_fraction") val offsetFraction: Double,
    val title: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    /** liseur-sync wire id; assigned on first sync, null until then. */
    @ColumnInfo(name = "wire_id") val wireId: String? = null,
)

/** One highlight or note anchored to a page: rectangles are normalized to page width/height. */
@Entity(tableName = "pdf_annotation")
data class PdfAnnotationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "book_id") val bookId: String,
    val page: Int,
    /** "HIGHLIGHT" or "NOTE". */
    val kind: String,
    /** JSON array of [left, top, right, bottom] fractions. */
    @ColumnInfo(name = "rects_json") val rectsJson: String,
    @ColumnInfo(name = "selected_text") val selectedText: String,
    val note: String,
    /** ARGB colour, or 0 for the default highlight tint. */
    val color: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    /** liseur-sync wire id; assigned on first sync, null until then. */
    @ColumnInfo(name = "wire_id") val wireId: String? = null,
)

@Entity(
    tableName = "pdf_annotation_sync",
    primaryKeys = ["peer_id", "local_id"],
)
data class PdfAnnotationSyncState(
    @ColumnInfo(name = "peer_id") val peerId: String,
    /** Stable wire id (`pdf1-` + 32 hex), or a remote id adopted on pull. */
    @ColumnInfo(name = "local_id") val localId: String,
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "work_id") val workId: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "rev") val rev: Long = 0,
    @ColumnInfo(name = "seq") val seq: Long = 0,
    @ColumnInfo(name = "acked_at") val ackedAt: Long = 0,
    @ColumnInfo(name = "deleted") val deleted: Boolean = false,
    @ColumnInfo(name = "pending_json") val pendingJson: String? = null,
)

@Entity(tableName = "pdf_annotation_cursor")
data class PdfAnnotationCursor(
    @PrimaryKey @ColumnInfo(name = "peer_id") val peerId: String,
    val seq: Long = 0,
)

@Dao
interface PdfBookDao {
    @Query("SELECT * FROM pdf_book WHERE book_id = :bookId")
    suspend fun book(bookId: String): PdfBookEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBook(book: PdfBookEntity)

    @Query("DELETE FROM pdf_book WHERE book_id = :bookId")
    suspend fun deleteBook(bookId: String)

    @Transaction
    suspend fun removeBook(bookId: String): PdfBookEntity? {
        val entity = book(bookId) ?: return null
        deleteAnnotations(bookId)
        deleteBookmarks(bookId)
        deleteProgress(bookId)
        deleteBook(bookId)
        return entity
    }

    @Query("SELECT EXISTS(SELECT 1 FROM pdf_book WHERE book_id = :bookId)")
    suspend fun containsBook(bookId: String): Boolean

    @Query("SELECT * FROM pdf_book")
    suspend fun allBooks(): List<PdfBookEntity>

    @Query("SELECT * FROM pdf_progress WHERE book_id = :bookId")
    suspend fun progress(bookId: String): PdfProgressEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProgress(progress: PdfProgressEntity)

    // A late pause or close must not recreate a deleted book's progress.
    @Transaction
    suspend fun saveIfPresent(position: PdfProgressEntity): Boolean {
        if (!containsBook(position.bookId)) return false
        val previous = progress(position.bookId)
        if (previous != null && previous.updatedAt > position.updatedAt) return false
        upsertProgress(position)
        return true
    }

    @Query("DELETE FROM pdf_progress WHERE book_id = :bookId")
    suspend fun deleteProgress(bookId: String)

    @Query("SELECT * FROM pdf_bookmark WHERE book_id = :bookId ORDER BY page, created_at")
    fun bookmarks(bookId: String): Flow<List<PdfBookmarkEntity>>

    @Query("SELECT * FROM pdf_bookmark WHERE book_id = :bookId AND page = :page ORDER BY created_at")
    suspend fun bookmarksAt(bookId: String, page: Int): List<PdfBookmarkEntity>

    @Insert
    suspend fun insertBookmark(bookmark: PdfBookmarkEntity): Long

    @Query("DELETE FROM pdf_bookmark WHERE id = :id")
    suspend fun deleteBookmark(id: Long)

    @Query("DELETE FROM pdf_bookmark WHERE book_id = :bookId")
    suspend fun deleteBookmarks(bookId: String)

    @Query("SELECT * FROM pdf_annotation WHERE book_id = :bookId ORDER BY page, created_at")
    fun annotations(bookId: String): Flow<List<PdfAnnotationEntity>>

    @Query("SELECT * FROM pdf_annotation ORDER BY updated_at DESC, id DESC")
    fun observeAllAnnotations(): Flow<List<PdfAnnotationEntity>>

    @Query("SELECT * FROM pdf_book ORDER BY title, book_id")
    fun observeAllBooks(): Flow<List<PdfBookEntity>>

    @Query("SELECT * FROM pdf_annotation WHERE book_id = :bookId AND page = :page ORDER BY created_at")
    suspend fun annotationsOnPage(bookId: String, page: Int): List<PdfAnnotationEntity>

    @Query("SELECT * FROM pdf_annotation WHERE book_id = :bookId ORDER BY page, created_at")
    suspend fun allAnnotations(bookId: String): List<PdfAnnotationEntity>

    @Query("SELECT * FROM pdf_annotation WHERE id = :id")
    suspend fun annotation(id: Long): PdfAnnotationEntity?

    @Query("SELECT * FROM pdf_annotation WHERE wire_id = :wireId LIMIT 1")
    suspend fun annotationByWireId(wireId: String): PdfAnnotationEntity?

    @Insert
    suspend fun insertAnnotation(annotation: PdfAnnotationEntity): Long

    @Update
    suspend fun updateAnnotation(annotation: PdfAnnotationEntity)

    @Query("UPDATE pdf_annotation SET wire_id = :wireId WHERE id = :id")
    suspend fun setAnnotationWireId(id: Long, wireId: String)

    @Query("DELETE FROM pdf_annotation WHERE id = :id")
    suspend fun deleteAnnotation(id: Long)

    @Query("DELETE FROM pdf_annotation WHERE book_id = :bookId")
    suspend fun deleteAnnotations(bookId: String)

    @Query("SELECT * FROM pdf_bookmark WHERE book_id = :bookId ORDER BY page, created_at")
    suspend fun allBookmarks(bookId: String): List<PdfBookmarkEntity>

    @Query("SELECT * FROM pdf_bookmark WHERE id = :id")
    suspend fun bookmark(id: Long): PdfBookmarkEntity?

    @Query("SELECT * FROM pdf_bookmark WHERE wire_id = :wireId LIMIT 1")
    suspend fun bookmarkByWireId(wireId: String): PdfBookmarkEntity?

    @Update
    suspend fun updateBookmark(bookmark: PdfBookmarkEntity)

    @Query("UPDATE pdf_bookmark SET wire_id = :wireId WHERE id = :id")
    suspend fun setBookmarkWireId(id: Long, wireId: String)

    @Query("SELECT * FROM pdf_annotation_sync WHERE peer_id = :peerId AND local_id = :localId")
    suspend fun syncState(peerId: String, localId: String): PdfAnnotationSyncState?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncState(state: PdfAnnotationSyncState)

    @Query("SELECT * FROM pdf_annotation_sync WHERE peer_id = :peerId AND book_id = :bookId")
    suspend fun syncStatesForBook(peerId: String, bookId: String): List<PdfAnnotationSyncState>

    @Query("SELECT * FROM pdf_annotation_sync WHERE peer_id = :peerId")
    suspend fun syncStatesForPeer(peerId: String): List<PdfAnnotationSyncState>

    @Query("DELETE FROM pdf_annotation_sync WHERE peer_id = :peerId AND local_id = :localId")
    suspend fun deleteSyncState(peerId: String, localId: String)

    @Query("SELECT * FROM pdf_annotation_cursor WHERE peer_id = :peerId")
    suspend fun cursor(peerId: String): PdfAnnotationCursor?

    @Query("SELECT COUNT(*) FROM pdf_annotation_sync WHERE peer_id = :peerId")
    suspend fun countAnnotationSyncForPeer(peerId: String): Int

    @Query("SELECT COUNT(*) FROM pdf_annotation_cursor WHERE peer_id = :peerId")
    suspend fun countAnnotationCursorForPeer(peerId: String): Int

    @Query("DELETE FROM pdf_annotation_sync WHERE peer_id = :peerId")
    suspend fun forgetAnnotationSyncPeer(peerId: String)

    @Query("DELETE FROM pdf_annotation_cursor WHERE peer_id = :peerId")
    suspend fun forgetAnnotationCursorPeer(peerId: String)

    @Query("UPDATE pdf_annotation_sync SET peer_id = :to WHERE peer_id = :from")
    suspend fun rekeyAnnotationSyncPeer(from: String, to: String)

    @Query("UPDATE pdf_annotation_cursor SET peer_id = :to WHERE peer_id = :from")
    suspend fun rekeyAnnotationCursorPeer(from: String, to: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCursor(cursor: PdfAnnotationCursor)
}

@Database(
    entities = [
        PdfBookEntity::class,
        PdfProgressEntity::class,
        PdfBookmarkEntity::class,
        PdfAnnotationEntity::class,
        PdfAnnotationSyncState::class,
        PdfAnnotationCursor::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class PdfBooksDatabase : RoomDatabase() {
    abstract fun pdfDao(): PdfBookDao

    companion object {
        const val NAME = "pdfbooks.db"

        fun create(context: Context): PdfBooksDatabase =
            Room
                .databaseBuilder(context.applicationContext, PdfBooksDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()

        private val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `pdf_annotation_sync` (
                        `peer_id` TEXT NOT NULL,
                        `local_id` TEXT NOT NULL,
                        `book_id` TEXT NOT NULL,
                        `work_id` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `rev` INTEGER NOT NULL,
                        `seq` INTEGER NOT NULL,
                        `acked_at` INTEGER NOT NULL,
                        `deleted` INTEGER NOT NULL,
                        `pending_json` TEXT,
                        PRIMARY KEY(`peer_id`, `local_id`)
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `pdf_annotation_cursor` (
                        `peer_id` TEXT NOT NULL,
                        `seq` INTEGER NOT NULL,
                        PRIMARY KEY(`peer_id`)
                    )"""
                )
            }
        }

        private val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `pdf_annotation` ADD COLUMN `wire_id` TEXT")
                db.execSQL("ALTER TABLE `pdf_bookmark` ADD COLUMN `wire_id` TEXT")
            }
        }
    }
}

// ---- outline JSON codec (org.json is part of the Android platform) ----

internal object PdfOutlineCodec {
    fun encode(entries: List<PdfOutlineEntry>): String {
        val array = org.json.JSONArray()
        entries.forEach { entry ->
            array.put(
                org.json.JSONObject()
                    .put("t", entry.title)
                    .put("p", entry.pageIndex)
                    .put("d", entry.depth),
            )
        }
        return array.toString()
    }

    fun decode(json: String?): List<PdfOutlineEntry> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = org.json.JSONArray(json)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val title = item.optString("t", "")
                    if (title.isEmpty()) continue
                    add(PdfOutlineEntry(title, item.optInt("p", -1), item.optInt("d", 1)))
                }
            }
        }.getOrElse { emptyList() }
    }
}

internal object PdfRectsCodec {
    fun encode(rects: List<FloatArray>): String {
        val array = org.json.JSONArray()
        rects.forEach { r ->
            array.put(org.json.JSONArray().put(r[0]).put(r[1]).put(r[2]).put(r[3]))
        }
        return array.toString()
    }

    fun decode(json: String?): List<FloatArray> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = org.json.JSONArray(json)
            buildList {
                for (i in 0 until array.length()) {
                    val r = array.optJSONArray(i) ?: continue
                    if (r.length() < 4) continue
                    add(
                        floatArrayOf(
                            r.getDouble(0).toFloat(),
                            r.getDouble(1).toFloat(),
                            r.getDouble(2).toFloat(),
                            r.getDouble(3).toFloat(),
                        ),
                    )
                }
            }
        }.getOrElse { emptyList() }
    }
}
