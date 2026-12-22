package com.chmouel.liseur.data.markdown

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow

/**
 * The per-account state of Markdown annotation sync.
 *
 * These three tables live beside the Markdown library in `mdbooks.db`, never in
 * `liseur.db`: annotation state, the cursor that delivered it and the local
 * marks it talks about must commit in one transaction. None of them has a
 * foreign key — an annotation row can be deleted by the reader while its sync
 * row is kept as tombstone memory, and a book can be removed while the
 * annotation state survives for a re-download of the same edition.
 *
 * Account keyed like `md_sync_*`: signing an account out drops these rows and
 * leaves the marks themselves on the device.
 */
@Entity(tableName = "md_annotation_sync", primaryKeys = ["account_key", "wire_id"])
data class MdAnnotationSync(
    @ColumnInfo(name = "account_key") val accountKey: String,
    @ColumnInfo(name = "wire_id") val wireId: String,
    /** The local `book_id` the mark hangs on. */
    @ColumnInfo(name = "book_id") val bookId: String,
    @ColumnInfo(name = "work_id") val workId: String,
    /** The last rev the server confirmed; 0 means it may not know this id. */
    val rev: Long = 0,
    /** The server's sequence at which that rev was observed. Compared across records. */
    val seq: Long = 0,
    /** Content fingerprint of the version the server confirmed; null until it has. */
    @ColumnInfo(name = "acked_fingerprint") val ackedFingerprint: String? = null,
    /** [PENDING_WRITE], [PENDING_DELETE] or null when nothing is in flight. */
    @ColumnInfo(name = "pending_kind") val pendingKind: String? = null,
    /** The exact request item sent, verbatim. Never reparsed or reserialized. */
    @ColumnInfo(name = "pending_json") val pendingJson: String? = null,
    /** The `base_rev` sent with a write, or the `rev` sent with a delete. */
    @ColumnInfo(name = "pending_rev") val pendingRev: Long = 0,
    @ColumnInfo(name = "pending_fingerprint") val pendingFingerprint: String? = null,
    /**
     * Content the server refused for a reason no retry can mend. Kept so the
     * same payload is not offered forever; a later edit changes the fingerprint.
     */
    @ColumnInfo(name = "rejected_fingerprint") val rejectedFingerprint: String? = null,
    /** Earliest epoch millis at which a deferred refusal may be tried again. */
    @ColumnInfo(name = "retry_not_before") val retryNotBefore: Long = 0,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = 0,
) {
    /** Whether a request for this row is still unanswered. */
    val pending: Boolean get() = pendingKind != null

    companion object {
        const val PENDING_WRITE = "write"
        const val PENDING_DELETE = "delete"
    }
}

/**
 * How far the account's annotation stream has been read.
 *
 * `high_water` is the account's annotation counter reading: an upper bound for
 * a first pass, never the resume point. `next_since` is the filtered stream's
 * resume point. They are two columns because writing one must never erase the
 * other. `reconciled_at = 0` means the first pass (high water, live sets, then
 * increments from that water mark) has not finished yet.
 */
@Entity(tableName = "md_annotation_cursor")
data class MdAnnotationCursor(
    @PrimaryKey @ColumnInfo(name = "account_key") val accountKey: String,
    @ColumnInfo(name = "high_water") val highWater: Long = 0,
    @ColumnInfo(name = "next_since") val nextSince: Long = 0,
    @ColumnInfo(name = "reconciled_at") val reconciledAt: Long = 0,
)

/**
 * When one work's live annotation set was last compared with this device.
 *
 * A missing row means the work has never been reconciled. Present rows are also
 * what lets a quiet round trust a work for a while instead of fetching its
 * live set every time.
 */
@Entity(tableName = "md_annotation_work", primaryKeys = ["account_key", "work_id"])
data class MdAnnotationWork(
    @ColumnInfo(name = "account_key") val accountKey: String,
    @ColumnInfo(name = "work_id") val workId: String,
    @ColumnInfo(name = "reconciled_at") val reconciledAt: Long = 0,
)

@Dao
abstract class MdAnnotationDao {
    @Query("SELECT * FROM md_annotation_sync WHERE account_key = :account")
    abstract suspend fun syncFor(account: String): List<MdAnnotationSync>

    @Query("SELECT * FROM md_annotation_sync WHERE account_key = :account AND wire_id = :wireId")
    abstract suspend fun syncRow(account: String, wireId: String): MdAnnotationSync?

    @Query("SELECT * FROM md_annotation_sync WHERE account_key = :account AND pending_kind IS NOT NULL")
    abstract suspend fun pendingFor(account: String): List<MdAnnotationSync>

    @Query("SELECT * FROM md_annotation_sync WHERE account_key = :account AND book_id = :bookId")
    abstract suspend fun syncForBook(account: String, bookId: String): List<MdAnnotationSync>

    /** The book's sync rows as they change, for the notebook's read-only notice map. */
    @Query("SELECT * FROM md_annotation_sync WHERE account_key = :account AND book_id = :bookId")
    abstract fun observeForBook(account: String, bookId: String): Flow<List<MdAnnotationSync>>

    @Query("SELECT * FROM md_annotation_sync WHERE account_key = :account AND work_id = :workId")
    abstract suspend fun syncForWork(account: String, workId: String): List<MdAnnotationSync>

    @Query("SELECT COUNT(*) FROM md_annotation_sync WHERE account_key = :account")
    abstract suspend fun syncCount(account: String): Int

    @Upsert
    abstract suspend fun upsertSync(row: MdAnnotationSync)

    @Upsert
    abstract suspend fun upsertSyncAll(rows: List<MdAnnotationSync>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putSync(row: MdAnnotationSync)

    @Query("DELETE FROM md_annotation_sync WHERE account_key = :account AND wire_id = :wireId")
    abstract suspend fun deleteSync(account: String, wireId: String)

    @Query("DELETE FROM md_annotation_sync WHERE account_key = :account")
    abstract suspend fun dropSync(account: String)

    @Query("UPDATE md_annotation_sync SET account_key = :to WHERE account_key = :from")
    abstract suspend fun rekeySync(from: String, to: String)

    @Query("SELECT * FROM md_annotation_cursor WHERE account_key = :account")
    abstract suspend fun cursor(account: String): MdAnnotationCursor?

    @Upsert
    abstract suspend fun putCursor(cursor: MdAnnotationCursor)

    @Query("DELETE FROM md_annotation_cursor WHERE account_key = :account")
    abstract suspend fun dropCursor(account: String)

    @Query("UPDATE md_annotation_cursor SET account_key = :to WHERE account_key = :from")
    abstract suspend fun rekeyCursor(from: String, to: String)

    @Query("SELECT * FROM md_annotation_work WHERE account_key = :account")
    abstract suspend fun works(account: String): List<MdAnnotationWork>

    @Query("SELECT * FROM md_annotation_work WHERE account_key = :account AND work_id = :workId")
    abstract suspend fun work(account: String, workId: String): MdAnnotationWork?

    @Upsert
    abstract suspend fun putWork(work: MdAnnotationWork)

    @Query("DELETE FROM md_annotation_work WHERE account_key = :account AND work_id = :workId")
    abstract suspend fun dropWork(account: String, workId: String)

    @Query("DELETE FROM md_annotation_work WHERE account_key = :account")
    abstract suspend fun dropWorks(account: String)

    @Query("UPDATE md_annotation_work SET account_key = :to WHERE account_key = :from")
    abstract suspend fun rekeyWorks(from: String, to: String)

    /** Every annotation sync row belonging to [account] across the three tables. */
    @Query(
        "SELECT (SELECT COUNT(*) FROM md_annotation_sync WHERE account_key = :account) + " +
            "(SELECT COUNT(*) FROM md_annotation_cursor WHERE account_key = :account) + " +
            "(SELECT COUNT(*) FROM md_annotation_work WHERE account_key = :account)",
    )
    abstract suspend fun countAccount(account: String): Int
}

/**
 * The store the annotation pass commits through.
 *
 * Thin on purpose: each method is one read or write the pass can combine in a
 * transaction. The later stages (outbound wire mapping, reconcile, inbound
 * landing) build on these rows and do not change their shape.
 */
class MdAnnotationStore(private val db: MdDatabase) {

    private val dao = db.annotationSync()

    suspend fun rows(account: String): List<MdAnnotationSync> = dao.syncFor(account)

    suspend fun row(account: String, wireId: String): MdAnnotationSync? = dao.syncRow(account, wireId)

    suspend fun pending(account: String): List<MdAnnotationSync> = dao.pendingFor(account)

    suspend fun rowsForBook(account: String, bookId: String): List<MdAnnotationSync> =
        dao.syncForBook(account, bookId)

    suspend fun rowsForWork(account: String, workId: String): List<MdAnnotationSync> =
        dao.syncForWork(account, workId)

    suspend fun put(row: MdAnnotationSync) = dao.upsertSync(row)

    suspend fun putAll(rows: List<MdAnnotationSync>) = dao.upsertSyncAll(rows)

    suspend fun remove(account: String, wireId: String) = dao.deleteSync(account, wireId)

    suspend fun cursor(account: String): MdAnnotationCursor? = dao.cursor(account)

    suspend fun putCursor(cursor: MdAnnotationCursor) = dao.putCursor(cursor)

    suspend fun works(account: String): List<MdAnnotationWork> = dao.works(account)

    suspend fun work(account: String, workId: String): MdAnnotationWork? = dao.work(account, workId)

    suspend fun putWork(work: MdAnnotationWork) = dao.putWork(work)

    suspend fun <T> inTransaction(body: suspend (MdAnnotationDao) -> T): T =
        db.withTransaction { body(dao) }
}
