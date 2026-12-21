package com.chmouel.liseur.data.markdown

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Storage for the fork's native Markdown reader.
 *
 * Deliberately a separate database (see [MdDatabase]): no table here touches
 * the upstream `liseur.db`, so upstream merges need no migration. The schema
 * follows mindoc/BookStack's document model — a chapter keeps both its raw
 * markdown and its rendered html, and the tree is built with parent_id plus
 * order_sort.
 */

/**
 * Where a Markdown book came from.
 *
 * [SERVER] is a bundle downloaded from a liseur-sync folder. It is a distinct
 * value rather than [ZIP] because the reader did not render it: the chapters
 * came out of the archive's manifest as they were exported, and a later
 * re-render on this device is a different book version.
 */
enum class MdSource { GITHUB, ZIP, FOLDER, SERVER }

/** A Markdown book imported into the local library. */
@Entity(tableName = "md_book")
data class MdBook(
    @PrimaryKey @ColumnInfo(name = "book_id") val bookId: String,
    val title: String,
    val author: String = "",
    val source: String,
    @ColumnInfo(name = "source_url") val sourceUrl: String? = null,
    /** Directory under filesDir/md/books/<bookId>/ holding the source tree. */
    @ColumnInfo(name = "root_path") val rootPath: String,
    @ColumnInfo(name = "cover_path") val coverPath: String? = null,
    @ColumnInfo(name = "chapter_count") val chapterCount: Int = 0,
    @ColumnInfo(name = "imported_at") val importedAt: Long = System.currentTimeMillis(),
    /**
     * Digest of the source tree this book was imported from.
     *
     * It is what lets a second device recognise a book it already has — a
     * server record, or another device's export — as the same book rather than
     * as a second copy of a book with the same name. Computed at import and on
     * demand for books imported before the column existed, see [MdBundle].
     */
    @ColumnInfo(name = "source_fingerprint") val sourceFingerprint: String? = null,
)

/**
 * One chapter. [ident] is the original path relative to the book root (the
 * key internal links resolve against). [markdown] is the source, [html] the
 * rendered, self-contained HTML the WebView shows. Both are stored, like
 * mindoc's `markdown` + `release`, so a renderer change can re-render without
 * re-importing.
 */
@Entity(
    tableName = "md_chapter",
    foreignKeys = [
        ForeignKey(
            entity = MdBook::class,
            parentColumns = ["book_id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("book_id"),
        Index(value = ["book_id", "ident"], unique = true),
        Index(value = ["book_id", "parent_id"]),
    ],
)
data class MdChapter(
    @PrimaryKey @ColumnInfo(name = "chapter_id") val chapterId: String,
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "parent_id") val parentId: String? = null,
    @ColumnInfo(name = "order_sort") val orderSort: Int = 0,
    val ident: String,
    val title: String,
    val level: Int = 0,
    val markdown: String,
    val html: String,
    /** Stable DOM anchor for this chapter, used in place of a Readium CFI. */
    val anchor: String,
)

/** An image/attachment extracted from the book, stored on the filesystem. */
@Entity(
    tableName = "md_asset",
    foreignKeys = [
        ForeignKey(
            entity = MdBook::class,
            parentColumns = ["book_id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("book_id")],
)
data class MdAsset(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "asset_id") val assetId: Long = 0,
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "rel_path") val relPath: String,
    @ColumnInfo(name = "file_path") val filePath: String,
    val type: String,
)

/** Reading position. Markdown has no CFI, so this is a stable DOM anchor. */
@Entity(
    tableName = "md_progress",
    primaryKeys = ["book_id"],
    foreignKeys = [
        ForeignKey(
            entity = MdBook::class,
            parentColumns = ["book_id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class MdProgress(
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "chapter_id") val chapterId: String,
    val anchor: String?,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis(),
    /**
     * Where the passage was, in words.
     *
     * [anchor] is a character offset into the rendered chapter, which is right
     * until the chapter is rendered again — a renderer change or a repair
     * re-import moves it. These four are the block and the words around the
     * position, so it can be found again after the offsets have moved. Null on
     * rows written before they were stored, and those still restore on the
     * offset alone.
     */
    val selector: String? = null,
    @ColumnInfo(name = "quote_before") val quoteBefore: String? = null,
    @ColumnInfo(name = "quote_highlight") val quoteHighlight: String? = null,
    @ColumnInfo(name = "quote_after") val quoteAfter: String? = null,
)

/** A bookmark: a chapter plus a stable anchor. */
@Entity(
    tableName = "md_bookmark",
    primaryKeys = ["book_id", "chapter_id", "anchor"],
    foreignKeys = [
        ForeignKey(
            entity = MdBook::class,
            parentColumns = ["book_id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class MdBookmark(
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "chapter_id") val chapterId: String,
    val anchor: String,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    /**
     * The passage this ribbon marks.
     *
     * The anchor alone is a hash of the text, which is enough to toggle a
     * bookmark but not to show it in a list or to scroll back to it. Null on
     * ribbons added before the column existed: those still open their chapter,
     * they just cannot say what they marked.
     */
    val text: String? = null,
    /** The chapter's title when the ribbon was placed, so the list needs no join. */
    val chapter: String? = null,
    /** The block and the words around it; see [MdProgress.selector]. */
    val selector: String? = null,
    @ColumnInfo(name = "quote_before") val quoteBefore: String? = null,
    @ColumnInfo(name = "quote_after") val quoteAfter: String? = null,
)

/** What the reader marked: a paragraph note or a highlight. */
@Entity(
    tableName = "md_note",
    primaryKeys = ["note_id"],
    foreignKeys = [
        ForeignKey(
            entity = MdBook::class,
            parentColumns = ["book_id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("book_id"), Index(value = ["book_id", "chapter_id"])],
)
data class MdNote(
    @ColumnInfo(name = "note_id") val noteId: String,
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "chapter_id") val chapterId: String,
    /** Stable DOM anchor; never a Readium CFI. */
    val anchor: String,
    val kind: String,
    @ColumnInfo(name = "selected_text") val selectedText: String? = null,
    val note: String? = null,
    val tint: String? = null,
    val chapter: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis(),
    /**
     * The block and the words around the passage; see [MdProgress.selector].
     *
     * The highlight itself is [selectedText], so it is not repeated here.
     */
    val selector: String? = null,
    @ColumnInfo(name = "quote_before") val quoteBefore: String? = null,
    @ColumnInfo(name = "quote_after") val quoteAfter: String? = null,
)

@Dao
abstract class MdBookDao {
    @Query("SELECT * FROM md_book ORDER BY imported_at DESC")
    abstract fun observeAll(): Flow<List<MdBook>>

    @Query("SELECT * FROM md_book")
    abstract suspend fun list(): List<MdBook>

    @Query("SELECT * FROM md_book WHERE book_id = :id")
    abstract suspend fun get(id: String): MdBook?

    @Upsert
    abstract suspend fun upsert(book: MdBook)

    @Insert
    abstract suspend fun insert(book: MdBook)

    @Query("DELETE FROM md_book WHERE book_id = :id")
    abstract suspend fun delete(id: String)
}

@Dao
abstract class MdChapterDao {
    @Query("SELECT * FROM md_chapter WHERE book_id = :bookId ORDER BY order_sort ASC")
    abstract fun observe(bookId: String): Flow<List<MdChapter>>

    @Query("SELECT * FROM md_chapter WHERE book_id = :bookId ORDER BY order_sort ASC")
    abstract suspend fun list(bookId: String): List<MdChapter>

    @Query("SELECT chapter_id FROM md_chapter WHERE book_id = :bookId")
    abstract suspend fun ids(bookId: String): List<String>

    @Query("SELECT * FROM md_chapter WHERE chapter_id = :id")
    abstract suspend fun get(id: String): MdChapter?

    @Query("SELECT * FROM md_chapter WHERE book_id = :bookId AND ident = :ident LIMIT 1")
    abstract suspend fun byIdent(bookId: String, ident: String): MdChapter?

    @Upsert
    abstract suspend fun upsertAll(chapters: List<MdChapter>)

    @Insert
    abstract suspend fun insertAll(chapters: List<MdChapter>)

    @Query("DELETE FROM md_chapter WHERE book_id = :bookId")
    abstract suspend fun deleteBook(bookId: String)
}

@Dao
abstract class MdAssetDao {
    @Query("SELECT * FROM md_asset WHERE book_id = :bookId")
    abstract suspend fun list(bookId: String): List<MdAsset>

    @Upsert
    abstract suspend fun upsertAll(assets: List<MdAsset>)

    @Query("DELETE FROM md_asset WHERE book_id = :bookId")
    abstract suspend fun deleteBook(bookId: String)
}

@Dao
abstract class MdNoteDao {
    @Query("SELECT * FROM md_note WHERE book_id = :bookId ORDER BY created_at DESC")
    abstract fun observe(bookId: String): Flow<List<MdNote>>

    @Query("SELECT * FROM md_note WHERE book_id = :bookId ORDER BY created_at DESC")
    abstract suspend fun list(bookId: String): List<MdNote>

    @Query("SELECT * FROM md_note WHERE book_id = :bookId AND chapter_id = :chapterId")
    abstract suspend fun forChapter(bookId: String, chapterId: String): List<MdNote>

    @Query("SELECT * FROM md_note WHERE note_id = :id")
    abstract suspend fun get(id: String): MdNote?

    /** One kind at a time, in reading order: the notebook lists them apart. */
    @Query(
        "SELECT * FROM md_note WHERE book_id = :bookId AND kind = :kind " +
            "ORDER BY chapter_id, created_at",
    )
    abstract fun observeKind(bookId: String, kind: String): Flow<List<MdNote>>

    @Upsert
    abstract suspend fun upsert(note: MdNote)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertMissing(note: MdNote): Long

    @Query("UPDATE md_note SET tint = :tint, updated_at = :at WHERE note_id = :id")
    abstract suspend fun setTint(id: String, tint: String, at: Long)

    /** Moves a note onto a re-keyed chapter (path repair), keeping its id. */
    @Query("UPDATE md_note SET chapter_id = :chapterId WHERE note_id = :id")
    abstract suspend fun repoint(id: String, chapterId: String)

    @Query("UPDATE md_note SET chapter_id = :to WHERE book_id = :bookId AND chapter_id = :from")
    abstract suspend fun rekey(bookId: String, from: String, to: String)

    @Query("DELETE FROM md_note WHERE note_id = :id")
    abstract suspend fun delete(id: String)
}

@Dao
abstract class MdProgressDao {
    @Query("SELECT * FROM md_progress WHERE book_id = :bookId")
    abstract fun observe(bookId: String): Flow<MdProgress?>

    @Query("SELECT * FROM md_progress WHERE book_id = :bookId")
    abstract suspend fun get(bookId: String): MdProgress?

    /** Every book's place, for the settings backup's `md_positions.json`. */
    @Query("SELECT * FROM md_progress")
    abstract suspend fun all(): List<MdProgress>

    @Upsert
    abstract suspend fun upsert(progress: MdProgress)

    @Query("UPDATE md_progress SET chapter_id = :to WHERE book_id = :bookId AND chapter_id = :from")
    abstract suspend fun rekey(bookId: String, from: String, to: String)

    @Query("DELETE FROM md_progress WHERE book_id = :bookId")
    abstract suspend fun clear(bookId: String)
}

@Dao
abstract class MdBookmarkDao {
    @Query("SELECT * FROM md_bookmark WHERE book_id = :bookId ORDER BY created_at DESC")
    abstract fun observe(bookId: String): Flow<List<MdBookmark>>

    @Query("SELECT * FROM md_bookmark WHERE book_id = :bookId ORDER BY created_at DESC")
    abstract suspend fun list(bookId: String): List<MdBookmark>

    @Upsert
    abstract suspend fun upsert(bookmark: MdBookmark)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertMissing(bookmark: MdBookmark): Long

    /** chapter_id is part of the key, so a collision replaces the old row. */
    @Query("UPDATE OR REPLACE md_bookmark SET chapter_id = :to WHERE book_id = :bookId AND chapter_id = :from")
    abstract suspend fun rekey(bookId: String, from: String, to: String)

    @Query("DELETE FROM md_bookmark WHERE book_id = :bookId AND chapter_id = :chapterId AND anchor = :anchor")
    abstract suspend fun delete(bookId: String, chapterId: String, anchor: String)

    @Query("SELECT COUNT(*) FROM md_bookmark WHERE book_id = :bookId AND chapter_id = :chapterId AND anchor = :anchor")
    abstract suspend fun exists(bookId: String, chapterId: String, anchor: String): Int
}
