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

    @Query("SELECT * FROM pdf_annotation WHERE book_id = :bookId AND page = :page ORDER BY created_at")
    suspend fun annotationsOnPage(bookId: String, page: Int): List<PdfAnnotationEntity>

    @Query("SELECT * FROM pdf_annotation WHERE book_id = :bookId ORDER BY page, created_at")
    suspend fun allAnnotations(bookId: String): List<PdfAnnotationEntity>

    @Query("SELECT * FROM pdf_annotation WHERE id = :id")
    suspend fun annotation(id: Long): PdfAnnotationEntity?

    @Insert
    suspend fun insertAnnotation(annotation: PdfAnnotationEntity): Long

    @Update
    suspend fun updateAnnotation(annotation: PdfAnnotationEntity)

    @Query("DELETE FROM pdf_annotation WHERE id = :id")
    suspend fun deleteAnnotation(id: Long)

    @Query("DELETE FROM pdf_annotation WHERE book_id = :bookId")
    suspend fun deleteAnnotations(bookId: String)
}

@Database(
    entities = [
        PdfBookEntity::class,
        PdfProgressEntity::class,
        PdfBookmarkEntity::class,
        PdfAnnotationEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class PdfBooksDatabase : RoomDatabase() {
    abstract fun pdfDao(): PdfBookDao

    companion object {
        const val NAME = "pdfbooks.db"

        fun create(context: Context): PdfBooksDatabase =
            Room
                .databaseBuilder(context.applicationContext, PdfBooksDatabase::class.java, NAME)
                .build()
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
