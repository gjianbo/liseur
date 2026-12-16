package com.chmouel.liseur.data.markdown

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert
import com.chmouel.liseur.companion.MdExplainStore

/**
 * One answer already paid for, kept so the same passage is not asked twice.
 *
 * An explanation is a question about one passage of one chapter at one answer
 * length and one model, so those four make the key: asking again on a different
 * model or with a longer answer setting is a different question, and finding the
 * old answer would be worse than sending the request.
 *
 * The row cascades with its book, like every other Markdown-derived table: a
 * book removed from the library must not leave answers about it behind.
 */
@Entity(
    tableName = "md_explain_answer",
    primaryKeys = ["book_id", "chapter_id", "answer_key"],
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
data class MdExplainAnswer(
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "chapter_id") val chapterId: String,
    /** The passage, the model and the answer length, hashed. */
    @ColumnInfo(name = "answer_key") val answerKey: String,
    /** The passage as it was written then, so the row can be read on its own. */
    val selection: String,
    val answer: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Dao
interface MdExplainAnswerDao {

    @Query(
        "SELECT answer FROM md_explain_answer " +
            "WHERE book_id = :bookId AND chapter_id = :chapterId AND answer_key = :key",
    )
    suspend fun answer(bookId: String, chapterId: String, key: String): String?

    @Upsert
    suspend fun save(row: MdExplainAnswer)

    /** Forgets answers older than [before], so the cache does not grow forever. */
    @Query("DELETE FROM md_explain_answer WHERE updated_at < :before")
    suspend fun dropOlderThan(before: Long): Int

    /** Keeps the [keep] newest answers of one book and forgets the rest. */
    @Query(
        "DELETE FROM md_explain_answer WHERE book_id = :bookId AND answer_key NOT IN (" +
            "SELECT answer_key FROM md_explain_answer WHERE book_id = :bookId " +
            "ORDER BY updated_at DESC LIMIT :keep)",
    )
    suspend fun keepNewest(bookId: String, keep: Int): Int

    @Query("SELECT COUNT(*) FROM md_explain_answer")
    suspend fun count(): Int
}

/**
 * The answers of one book, as the explainer sees them.
 *
 * The explainer is written against this rather than against Room, so the
 * conversation it keeps can be tested without a database (see
 * `MdExplainThreadTest` and `MdExplainerTest`).
 */
class MdExplainAnswers(
    private val dao: MdExplainAnswerDao,
    private val now: () -> Long = System::currentTimeMillis,
) : MdExplainStore {

    override suspend fun answer(bookId: String, chapterId: String, key: String): String? =
        dao.answer(bookId, chapterId, key)

    override suspend fun save(bookId: String, chapterId: String, key: String, selection: String, answer: String) {
        val at = now()
        dao.save(
            MdExplainAnswer(
                bookId = bookId,
                chapterId = chapterId,
                answerKey = key,
                selection = selection,
                answer = answer,
                updatedAt = at,
            ),
        )
        // A cache is a convenience, not an archive: an answer older than
        // MAX_AGE_MS is not worth a lookup, and a book cannot keep more than
        // MAX_PER_BOOK of them however long the reader keeps asking.
        dao.dropOlderThan(at - MAX_AGE_MS)
        dao.keepNewest(bookId, MAX_PER_BOOK)
    }

    companion object {
        /** How long a kept answer is served: 90 days. */
        const val MAX_AGE_MS = 90L * 24 * 60 * 60 * 1000

        /** The newest answers kept for one book; older ones are dropped. */
        const val MAX_PER_BOOK = 200
    }
}
