package com.chmouel.liseur.data.markdown

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.withTransaction

/** The two feeds a Markdown book rides, kept apart because they compact apart. */
enum class MdSyncStream(val wire: String) {
    /** `/v1/changes`: reading positions and explicit status acts. */
    POSITIONS("positions"),
    ;

    companion object {
        fun of(wire: String): MdSyncStream? = entries.firstOrNull { it.wire == wire }
    }
}

@Dao
abstract class MdSyncDao {

    @Query("SELECT * FROM md_sync_cursor WHERE account_key = :account AND stream = :stream")
    abstract suspend fun cursor(account: String, stream: String): MdSyncCursor?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putCursor(cursor: MdSyncCursor)

    @Query("DELETE FROM md_sync_cursor WHERE account_key = :account")
    abstract suspend fun dropCursors(account: String)

    /**
     * IGNORE rather than REPLACE: a page is re-read whenever the transaction
     * that would have advanced the cursor did not commit, and the second read
     * of the same event must not overwrite what the first one stored — the
     * first copy is the one a projection may already be halfway through.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertEvent(event: MdSyncEvent): Long

    @Query(
        "SELECT * FROM md_sync_event WHERE account_key = :account AND stream = :stream " +
            "ORDER BY seq ASC",
    )
    abstract suspend fun events(account: String, stream: String): List<MdSyncEvent>

    @Query(
        "SELECT * FROM md_sync_event WHERE account_key = :account AND stream = :stream " +
            "ORDER BY seq ASC LIMIT :limit",
    )
    abstract suspend fun eventsPage(account: String, stream: String, limit: Int): List<MdSyncEvent>

    @Query(
        "SELECT * FROM md_sync_event WHERE account_key = :account AND stream = :stream " +
            "AND reason = :reason ORDER BY seq ASC",
    )
    abstract suspend fun eventsWithReason(account: String, stream: String, reason: String): List<MdSyncEvent>

    @Query("DELETE FROM md_sync_event WHERE account_key = :account AND stream = :stream AND seq = :seq")
    abstract suspend fun dropEvent(account: String, stream: String, seq: Long)

    @Query("DELETE FROM md_sync_event WHERE account_key = :account AND stream = :stream AND work_id = :workId")
    abstract suspend fun dropEventsOfWork(account: String, stream: String, workId: String)

    @Query("DELETE FROM md_sync_event WHERE account_key = :account")
    abstract suspend fun dropEvents(account: String)

    @Query("SELECT COUNT(*) FROM md_sync_event WHERE account_key = :account")
    abstract suspend fun eventCount(account: String): Int

    @Query(
        "SELECT COUNT(*) FROM md_sync_event WHERE account_key = :account AND reason = :reason",
    )
    abstract suspend fun eventCountWithReason(account: String, reason: String): Int

    /**
     * Marks a retryable row as unplaceable. Only `reason` changes; the payload
     * and every other column stay exactly as they were received. The
     * `reason = 'pending'` guard keeps a row that has already moved on (or one
     * still waiting for its book) from being rewritten.
     */
    @Query(
        "UPDATE md_sync_event SET reason = :reason WHERE account_key = :account " +
            "AND stream = :stream AND seq = :seq AND reason = 'pending'",
    )
    abstract suspend fun markPendingEventReason(
        account: String,
        stream: String,
        seq: Long,
        reason: String,
    ): Int

    /**
     * The same terminal mark for a row that was waiting for its book and was
     * found unplaceable by the first pass that could bind it. `unbound` never
     * ages out; it only leaves that state when the event is applied, dropped,
     * or found terminal for this copy.
     */
    @Query(
        "UPDATE md_sync_event SET reason = :reason WHERE account_key = :account " +
            "AND stream = :stream AND seq = :seq AND reason = 'unbound'",
    )
    abstract suspend fun markUnboundEventReason(
        account: String,
        stream: String,
        seq: Long,
        reason: String,
    ): Int

    @Query("SELECT COALESCE(SUM(LENGTH(payload)), 0) FROM md_sync_event WHERE account_key = :account")
    abstract suspend fun eventBytes(account: String): Long

    /** The oldest records, for the pruning that keeps the staging bounded. */
    @Query(
        "SELECT * FROM md_sync_event WHERE account_key = :account " +
            "ORDER BY received_at ASC, seq ASC LIMIT :limit",
    )
    abstract suspend fun oldestEvents(account: String, limit: Int): List<MdSyncEvent>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putSeed(seed: MdSyncSeed)

    @Query("SELECT * FROM md_sync_seed WHERE account_key = :account ORDER BY requested_at ASC")
    abstract suspend fun seeds(account: String): List<MdSyncSeed>

    @Query("SELECT * FROM md_sync_seed WHERE account_key = :account AND work_id = :workId")
    abstract suspend fun seed(account: String, workId: String): MdSyncSeed?

    @Query("DELETE FROM md_sync_seed WHERE account_key = :account AND work_id = :workId")
    abstract suspend fun dropSeed(account: String, workId: String)

    @Query("DELETE FROM md_sync_seed WHERE account_key = :account")
    abstract suspend fun dropSeeds(account: String)

    @Query("SELECT * FROM md_sync_pushed WHERE account_key = :account")
    abstract suspend fun pushed(account: String): List<MdSyncPushed>

    @Query("SELECT * FROM md_sync_pushed WHERE account_key = :account AND book_id = :bookId")
    abstract suspend fun pushedFor(account: String, bookId: String): MdSyncPushed?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putPushed(pushed: MdSyncPushed)

    /** Plants the baseline marker for a book without overwriting a real confirmation. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun seedPushed(pushed: MdSyncPushed): Long

    @Query("DELETE FROM md_sync_pushed WHERE account_key = :account")
    abstract suspend fun dropPushed(account: String)

    @Query("SELECT * FROM md_sync_baseline WHERE account_key = :account")
    abstract suspend fun baseline(account: String): MdSyncBaseline?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putBaseline(baseline: MdSyncBaseline)

    @Query("DELETE FROM md_sync_baseline WHERE account_key = :account")
    abstract suspend fun dropBaselines(account: String)

    /**
     * Forgets what was sent for books that are no longer here.
     *
     * No account in the predicate: the book is gone from this device entirely,
     * and every account's record of having sent it is equally stale. What this
     * buys is that a re-download starts as a fresh binding — marked for its own
     * head — instead of believing a revision it no longer holds.
     */
    @Query("DELETE FROM md_sync_pushed WHERE book_id IN (:bookIds)")
    abstract suspend fun dropPushedFor(bookIds: List<String>)

    @Query("DELETE FROM md_sync_pushed WHERE account_key = :account AND book_id = :bookId")
    abstract suspend fun dropPushedBook(account: String, bookId: String)

    @Query("SELECT * FROM md_sync_status WHERE account_key = :account AND work_id = :workId")
    abstract suspend fun appliedStatus(account: String, workId: String): MdSyncStatus?

    @Upsert
    abstract suspend fun putAppliedStatus(status: MdSyncStatus)

    @Query("DELETE FROM md_sync_status WHERE book_id IN (:bookIds)")
    abstract suspend fun dropStatusesFor(bookIds: List<String>)

    @Query("DELETE FROM md_sync_status WHERE account_key = :account")
    abstract suspend fun dropStatuses(account: String)

    @Query("UPDATE md_sync_status SET account_key = :to WHERE account_key = :from")
    abstract suspend fun rekeyStatuses(from: String, to: String)

    /** Every M2 sync row belonging to [account] across the four tables. */
    @Query(
        "SELECT (SELECT COUNT(*) FROM md_sync_cursor WHERE account_key = :account) + " +
            "(SELECT COUNT(*) FROM md_sync_event WHERE account_key = :account) + " +
            "(SELECT COUNT(*) FROM md_sync_seed WHERE account_key = :account) + " +
            "(SELECT COUNT(*) FROM md_sync_pushed WHERE account_key = :account) + " +
            "(SELECT COUNT(*) FROM md_sync_baseline WHERE account_key = :account) + " +
            "(SELECT COUNT(*) FROM md_download_candidate WHERE account_key = :account) + " +
            "(SELECT COUNT(*) FROM md_catalog_rescan WHERE account_key = :account) + " +
            "(SELECT COUNT(*) FROM md_sync_status WHERE account_key = :account)",
    )
    abstract suspend fun accountRowCount(account: String): Int

    @Query("UPDATE md_sync_cursor SET account_key = :to WHERE account_key = :from")
    abstract suspend fun rekeyCursors(from: String, to: String)

    @Query("UPDATE md_sync_event SET account_key = :to WHERE account_key = :from")
    abstract suspend fun rekeyEvents(from: String, to: String)

    @Query("UPDATE md_sync_seed SET account_key = :to WHERE account_key = :from")
    abstract suspend fun rekeySeeds(from: String, to: String)

    @Query("UPDATE md_sync_pushed SET account_key = :to WHERE account_key = :from")
    abstract suspend fun rekeyPushed(from: String, to: String)

    @Query("UPDATE md_sync_baseline SET account_key = :to WHERE account_key = :from")
    abstract suspend fun rekeyBaselines(from: String, to: String)

    @Query("SELECT * FROM md_download_candidate WHERE account_key = :account ORDER BY remote_id")
    abstract suspend fun candidates(account: String): List<MdDownloadCandidate>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putCandidates(candidates: List<MdDownloadCandidate>)

    @Query("DELETE FROM md_download_candidate WHERE account_key = :account")
    abstract suspend fun dropCandidates(account: String)

    @Query("UPDATE md_download_candidate SET account_key = :to WHERE account_key = :from")
    abstract suspend fun rekeyCandidates(from: String, to: String)

    @Query("SELECT EXISTS(SELECT 1 FROM md_catalog_rescan WHERE account_key = :account AND requested_at > 0)")
    abstract suspend fun catalogRescanCompleted(account: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putRescan(rescan: MdCatalogRescan)

    @Query("DELETE FROM md_catalog_rescan WHERE account_key = :account")
    abstract suspend fun clearRescan(account: String)

    @Query("UPDATE md_catalog_rescan SET account_key = :to WHERE account_key = :from")
    abstract suspend fun rekeyRescan(from: String, to: String)
}

/**
 * The store the receiver commits through.
 *
 * Every method here is one step of the protocol in ADR 85 §3.2, and the
 * transaction boundary is the caller's: a page is applied, stored and the
 * cursor advanced inside one `withTransaction`, so the only states a crash can
 * leave are "that page was not read" and "that page was finished".
 */
class MdSyncStore(private val db: MdDatabase) {

    private val dao = db.sync()

    suspend fun cursor(account: String, stream: MdSyncStream): Long? =
        dao.cursor(account, stream.wire)?.seq

    /** Where to resume: the stored cursor, or 0 for an account that never synced. */
    suspend fun resumeFrom(account: String, stream: MdSyncStream): Long =
        cursor(account, stream) ?: 0L

    /**
     * Plants the cursor at [seq] without reading anything before it.
     *
     * Used after a `/v1/heads` snapshot: the heads already said what the newest
     * op per work is, so replaying the account's history before that point
     * would only re-apply what the snapshot just settled.
     */
    suspend fun establish(account: String, stream: MdSyncStream, seq: Long, now: Long) {
        dao.putCursor(MdSyncCursor(account, stream.wire, seq, now))
    }

    /** Forgets where this account got to, so the next pass asks the server again. */
    suspend fun forgetCursor(account: String, stream: MdSyncStream) {
        dao.putCursor(MdSyncCursor(account, stream.wire, 0, 0))
    }

    suspend fun events(account: String, stream: MdSyncStream): List<MdSyncEvent> =
        dao.events(account, stream.wire)

    suspend fun events(account: String, stream: MdSyncStream, reason: String): List<MdSyncEvent> =
        dao.eventsWithReason(account, stream.wire, reason)

    suspend fun eventCount(account: String): Int = dao.eventCount(account)

    /** How many rows of [account] are kept for [reason] (e.g. `unplaceable`). */
    suspend fun eventCount(account: String, reason: String): Int =
        dao.eventCountWithReason(account, reason)

    suspend fun eventBytes(account: String): Long = dao.eventBytes(account)

    suspend fun seeds(account: String): List<MdSyncSeed> = dao.seeds(account)

    suspend fun needsSeed(account: String, workId: String, reason: String, now: Long) {
        dao.putSeed(MdSyncSeed(account, workId, reason, now))
    }

    suspend fun seedHandled(account: String, workId: String) = dao.dropSeed(account, workId)

    /** The revision of [bookId] this device last sent, if any. */
    suspend fun pushedRevision(account: String, bookId: String): Long? =
        dao.pushedFor(account, bookId)?.revision

    /** Drops the send records of books that have been removed. */
    suspend fun forgetPushed(bookIds: List<String>) {
        if (bookIds.isEmpty()) return
        dao.dropPushedFor(bookIds)
    }

    /** Records that [revision] has been accepted by the server for [bookId]. */
    suspend fun markPushed(account: String, bookId: String, revision: Long, now: Long) {
        dao.putPushed(
            MdSyncPushed(
                account, bookId, revision, now,
                state = if (revision == 0L) MdSyncPushed.STATE_SEEDED else MdSyncPushed.STATE_CONFIRMED,
            ),
        )
    }

    /** Records a baseline marker only when no confirmation or conflict exists yet. */
    suspend fun seedIfUnwritten(account: String, bookId: String, now: Long) {
        dao.seedPushed(MdSyncPushed(account, bookId, 0L, now, state = MdSyncPushed.STATE_SEEDED))
    }

    /** Records a server `applied`/`duplicate` answer for one exact op. */
    suspend fun confirmPushed(account: String, bookId: String, revision: Long, opId: String, now: Long) {
        dao.putPushed(MdSyncPushed(account, bookId, revision, now, opId = opId, state = MdSyncPushed.STATE_CONFIRMED))
    }

    /** Records that the server refused this exact op; it must not be replayed verbatim. */
    suspend fun markConflict(account: String, bookId: String, revision: Long, opId: String, now: Long) {
        dao.putPushed(MdSyncPushed(account, bookId, revision, now, opId = opId, state = MdSyncPushed.STATE_CONFLICT))
    }

    suspend fun pushed(account: String, bookId: String): MdSyncPushed? = dao.pushedFor(account, bookId)

    suspend fun retryConflict(account: String, bookId: String, opId: String, now: Long) {
        val row = dao.pushedFor(account, bookId) ?: return
        if (row.state == MdSyncPushed.STATE_CONFLICT) {
            dao.putPushed(row.copy(opId = opId, pushedAt = now, state = MdSyncPushed.STATE_RETRY))
        }
    }

    /** Records the server sequence of a locally accepted status act for [workId]. */
    suspend fun recordLocalStatusAccepted(account: String, workId: String, bookId: String, seq: Long) {
        db.withTransaction {
            val existing = dao.appliedStatus(account, workId)
            if (existing != null && existing.bookId == bookId && existing.seq >= seq) return@withTransaction
            dao.putAppliedStatus(MdSyncStatus(account, workId, bookId, maxOf(existing?.seq ?: 0L, seq)))
        }
    }

    /** A lower authoritative snapshot replaces the old sequence space. */
    suspend fun resetReceivedPositions(account: String) {
        dao.dropEvents(account)
        dao.dropSeeds(account)
        dao.dropPushed(account)
        dao.dropStatuses(account)
    }

    /** Whether this account's baseline was rebuilt; a cursor without one is owed a rebuild. */
    suspend fun baselineRebuilt(account: String): Boolean = dao.baseline(account) != null

    suspend fun markBaseline(account: String, now: Long) {
        dao.putBaseline(MdSyncBaseline(account, now))
    }

    /**
     * Runs [body] with the page's events and cursor in one transaction.
     *
     * The body gets the DAO so it can insert, apply and drop as it goes; the
     * cursor is written by the caller inside the same block, never outside it.
     */
    suspend fun <T> inTransaction(body: suspend (MdSyncDao) -> T): T =
        db.withTransaction { body(dao) }

    suspend fun insert(dao: MdSyncDao, event: MdSyncEvent): Boolean =
        dao.insertEvent(event) != -1L

    suspend fun advance(dao: MdSyncDao, account: String, stream: MdSyncStream, seq: Long, now: Long) {
        // Never backwards: a short page's last seq may sit below a cursor a
        // previous pass already reached.
        val current = dao.cursor(account, stream.wire)?.seq ?: 0L
        dao.putCursor(MdSyncCursor(account, stream.wire, maxOf(current, seq), now))
    }

    suspend fun drop(dao: MdSyncDao, event: MdSyncEvent) =
        dao.dropEvent(event.accountKey, event.stream, event.seq)

    /**
     * Changes a staged row's [reason] to [reason], touching no other column.
     *
     * Only a row still waiting to be placed (`pending`) or still waiting for
     * its book (`unbound`) can be marked; anything else is left alone and the
     * answer is false.
     */
    suspend fun markReason(dao: MdSyncDao, event: MdSyncEvent, reason: String): Boolean =
        when (event.reason) {
            MdSyncEvent.REASON_PENDING ->
                dao.markPendingEventReason(event.accountKey, event.stream, event.seq, reason) > 0
            MdSyncEvent.REASON_UNBOUND ->
                dao.markUnboundEventReason(event.accountKey, event.stream, event.seq, reason) > 0
            else -> false
        }

    /**
     * Drops the staged payloads of one work and asks for its head instead.
     *
     * Called when a book's download is removed: the payloads are about a file
     * this device no longer has, and keeping them would apply a position to a
     * book that is not here. What must not be lost is the fact that the feed no
     * longer holds them, which is what the seed mark says.
     */
    suspend fun forgetWork(account: String, workId: String, reason: String, now: Long) {
        db.withTransaction {
            dao.putSeed(MdSyncSeed(account, workId, reason, now))
            MdSyncStream.entries.forEach { dao.dropEventsOfWork(account, it.wire, workId) }
        }
    }

    /**
     * Everything about one account, gone.
     *
     * Signing out has to take the cursor with it: an account that logs back in
     * later is a new session and must not resume on the previous one's word.
     */
    suspend fun forgetAccount(account: String) {
        db.withTransaction {
            dao.dropCursors(account)
            dao.dropEvents(account)
            dao.dropSeeds(account)
            dao.dropPushed(account)
            dao.dropBaselines(account)
            dao.dropCandidates(account)
            dao.clearRescan(account)
            dao.dropStatuses(account)
            // The annotation stream's per-account state goes with the
            // position stream's. The marks themselves stay on the device;
            // signing in again treats them as never-confirmed creates.
            val annotations = db.annotationSync()
            annotations.dropSync(account)
            annotations.dropCursor(account)
            annotations.dropWorks(account)
        }
    }

    /**
     * Moves everything an account had confirmed from [from] to [to].
     *
     * Answers false, changing nothing, when [to] already holds any sync row in
     * this database — merging two accounts' cursors, events or annotation
     * state would silently mix what each server confirmed. Carrying the main
     * database's rows has to be refused as a whole in that case, which is why
     * the check is done here, where both databases' Markdown tables are visible.
     */
    suspend fun rekeyAccount(from: String, to: String): Boolean {
        if (from == to) return true
        return db.withTransaction {
            val annotations = db.annotationSync()
            if (dao.accountRowCount(to) > 0 || annotations.countAccount(to) > 0) {
                return@withTransaction false
            }
            dao.rekeyCursors(from, to)
            dao.rekeyEvents(from, to)
            dao.rekeySeeds(from, to)
            dao.rekeyPushed(from, to)
            dao.rekeyBaselines(from, to)
            dao.rekeyCandidates(from, to)
            dao.rekeyRescan(from, to)
            dao.rekeyStatuses(from, to)
            annotations.rekeySync(from, to)
            annotations.rekeyCursor(from, to)
            annotations.rekeyWorks(from, to)
            // Ownership lives on the marks themselves, not on the sync
            // tables, so a rekey carries it too in the same transaction.
            db.notes().rekeyOwner(from, to)
            db.bookmarks().rekeyOwner(from, to)
            true
        }
    }

    /**
     * Whether this account already holds any Markdown sync row in either the
     * position tables or the annotation tables.
     *
     * The main database cannot see these rows when it decides whether a
     * rekey's target key is free, so the account repository asks here first.
     */
    suspend fun accountOccupied(account: String): Boolean = db.withTransaction {
        dao.accountRowCount(account) > 0 || db.annotationSync().countAccount(account) > 0
    }

    /**
     * Keeps the staging bounded, oldest first.
     *
     * Has to run in a transaction with the caller's work, because a payload may
     * only be dropped once the seed mark that replaces it is written: dropping
     * first would leave the work silently missing an op.
     */
    suspend fun prune(
        dao: MdSyncDao,
        account: String,
        now: Long,
        keepDays: Int = KEEP_DAYS,
        maxEvents: Int = MAX_EVENTS,
        maxBytes: Long = MAX_BYTES,
    ) {
        val cutoff = now - keepDays * 24L * 60 * 60 * 1000
        var count = dao.eventCount(account)
        var bytes = dao.eventBytes(account)
        // Age is a reason to drop something even when there is room for it: a
        // payload for a book that never arrived is not a queue, and the seed
        // mark is what makes it recoverable. Asking the oldest row is one
        // indexed lookup, and without it this whole rule would never run.
        val oldestAt = dao.oldestEvents(account, 1).firstOrNull()?.receivedAt
        if (count <= maxEvents && bytes <= maxBytes && (oldestAt == null || oldestAt > cutoff)) {
            return
        }

        // Two reasons to drop a row, and either is enough: the staging is over
        // its bounds, or the row itself is older than the retention window. The
        // row that goes first is always the oldest, so a work's events leave in
        // the order they arrived.
        while (count > 0) {
            val oldest = dao.oldestEvents(account, PRUNE_BATCH)
            if (oldest.isEmpty()) return
            var dropped = 0
            for (event in oldest) {
                val overCapacity = count > maxEvents || bytes > maxBytes
                val expired = event.receivedAt <= cutoff
                if (!overCapacity && !expired) return
                dao.putSeed(MdSyncSeed(account, event.workId, SEED_EVICTED, now))
                dao.dropEvent(event.accountKey, event.stream, event.seq)
                count--
                bytes -= event.payload.length.toLong()
                dropped++
            }
            if (dropped == 0) return
        }
    }

    companion object {
        /**
         * How long a payload may wait for the book it belongs to.
         *
         * Thirty days is the plan's first estimate; the real number comes from
         * what M2's samples show a technical book's feed weighs. It is a single
         * constant so that measurement only has to change one line.
         */
        const val KEEP_DAYS = 30

        /** Provisional caps, pending the same measurement. */
        const val MAX_EVENTS = 2_000
        const val MAX_BYTES = 8L * 1024 * 1024

        const val SEED_EVICTED = "staging_evicted"
        const val SEED_DOWNLOAD_REMOVED = "download_removed"
        const val SEED_RESYNC = "resync_required"
        const val SEED_NEW_BINDING = "new_binding"
        const val SEED_CONFLICT = "conflict"

        private const val PRUNE_BATCH = 100
    }
}
