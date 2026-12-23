package com.chmouel.liseur.data.liseursync

import android.util.Log
import com.chmouel.liseur.data.markdown.MdSyncDao
import com.chmouel.liseur.data.markdown.MdSyncEvent
import com.chmouel.liseur.data.markdown.MdSyncStore
import com.chmouel.liseur.data.markdown.MdSyncStream

/**
 * Same literal as `LiseurSyncPositionSync.TAG`, which is private to that file.
 * Downgrade lines are filtered with `adb logcat -s liseur-sync-positions`.
 */
internal const val MD_POSITION_LOG_TAG = "liseur-sync-positions"

/** One line per staged event this copy of the book had to give up on. */
internal fun logMdPositionDowngrade(event: MdSyncEvent, reason: MdUnplaceableReason) {
    Log.i(
        MD_POSITION_LOG_TAG,
        "Markdown position downgraded: work_id=${event.workId} seq=${event.seq} " +
            "kind=${event.kind} reason=${reason.wire}",
    )
}

/**
 * Applies the account's position feed to the Markdown books on this device.
 *
 * Three things make this its own class rather than a branch of the EPUB
 * engine. The feed is account-wide and cannot be filtered by work, so most of
 * every page is somebody else's book. Positions live in `mdbooks.db`, so the
 * event, the applied position and the cursor commit together — which a cursor
 * in the main database could not offer. And a Markdown book may simply not be
 * here yet: its ops wait in the staging table until the book arrives.
 *
 * The two collaborators are the two decisions this class does not make:
 * [bind] answers "is this work one of my Markdown books", [apply] answers
 * "what does this position mean for it". Order, dedupe, cursor, staging and
 * pruning are here, and they are the same for both.
 */
class MdPositionReceiver(
    private val store: MdSyncStore,
    private val bind: suspend (workId: String) -> String?,
    private val apply: suspend (event: MdSyncEvent, bookId: String) -> MdApplyOutcome,
    private val now: () -> Long = System::currentTimeMillis,
    /**
     * Runs after the page's transaction commits, with the books whose positions
     * moved.
     *
     * The shelf lives in the main database, which cannot be in this one's
     * transaction. Projecting here rather than inside keeps the two apart
     * honestly: a crash between the two leaves the position stored and the shelf
     * one pass behind, and the projection is derived from what is stored, so the
     * next pass repairs it. The other order — projecting first — would let a
     * crash leave the shelf claiming a place the reader will not open at.
     */
    private val afterCommit: suspend (books: Set<String>) -> Unit = {},
) {

    companion object {
        /**
         * How long a `RETRY` may stay unapplied before it is let go.
         *
         * Seven days gives a real temporary problem a sync cycle or two, while
         * staying far below the thirty-day staging retention. `unbound` is not
         * bounded by this: without the book there is no position to apply.
         */
        internal const val STUCK_DAYS = 7

        internal const val STUCK_DAYS_MS = STUCK_DAYS * 24L * 60 * 60 * 1000
    }

    /**
     * Applies one page and advances past it.
     *
     * The whole page is one transaction. A crash before the commit leaves the
     * cursor where it was and nothing applied, so the page is read again; a
     * crash after it leaves the page done. There is no state in between, which
     * is the only reason re-reading a page is safe.
     *
     * What was staged earlier is drained first, in the same transaction. That
     * is what keeps a work's events in `seq` order: a book downloaded now may
     * have events waiting from several pages back, and applying today's page
     * before them would move the reader backwards.
     */
    suspend fun receive(account: String, page: MdChangesPage): MdReceiveReport {
        val moved = mutableSetOf<String>()
        val report = store.inTransaction { dao ->
            // The same `moved` the page's own applications use: what the drain
            // lands here is just as much a change of place as what arrives in
            // the page, and the shelf has to hear about both.
            val earlier = drainLocked(dao, account, moved)
            var applied = earlier.applied
            var degraded = earlier.degraded
            var fresh = 0

            for (op in page.ops) {
                if (op.workId.isBlank()) continue
                // A work whose older event could not be applied stays blocked:
                // its newer events are stored, not applied, so the order holds
                // for that book even while another book keeps syncing.
                val blocked = op.workId in earlier.blocked
                val boundBook = bind(op.workId)
                val bookId = if (blocked || op.unsupportedLocator) null else boundBook
                val event = MdSyncEvent(
                    accountKey = account,
                    stream = MdSyncStream.POSITIONS.wire,
                    seq = op.seq,
                    workId = op.workId,
                    opId = op.opId,
                    kind = op.kind,
                    payload = op.payload,
                    reason = when {
                        op.unsupportedLocator -> MdSyncEvent.REASON_UNSUPPORTED
                        blocked -> MdSyncEvent.REASON_PENDING
                        bookId == null -> MdSyncEvent.REASON_UNBOUND
                        else -> MdSyncEvent.REASON_PENDING
                    },
                    receivedAt = now(),
                )
                // A re-read page is not an error: the same event arrives twice
                // whenever the first attempt's transaction did not commit.
                // The feed is account-wide: most of every page is another
                // work's business. A work with no book here is only staged when
                // the op is *visibly* a Markdown position — it carries an md
                // locator — because that is what a book downloaded later will
                // want. Anything else is skipped rather than stored: a staging
                // table that filled with every EPUB op on the account would
                // exhaust its own caps and drop the Markdown ones.
                if (boundBook == null && op.locator == null) continue
                if (!store.insert(dao, event)) continue
                fresh++

                if (bookId == null) {
                    // Unbound, blocked behind an older event, or a payload this
                    // build cannot read: the record keeps it for the day the
                    // book arrives or a newer build can place it.
                    continue
                }
                when (val outcome = apply(event, bookId)) {
                    MdApplyOutcome.Done -> {
                        store.drop(dao, event)
                        applied++
                        moved += bookId
                    }
                    is MdApplyOutcome.Unplaceable -> {
                        if (downgrade(dao, event, outcome.reason)) degraded++
                    }
                    // Still the book row's race: the row stays pending and
                    // keeps blocking this work's later events on later passes.
                    MdApplyOutcome.Retry, MdApplyOutcome.DeferredStatus -> Unit
                }
            }

            store.prune(dao, account, now())
            // A stalled `has_more` page has no advanceable seq: leaving the
            // cursor where it is keeps the next run reading from the same
            // place instead of skipping the head of the feed.
            page.advanceTo?.let { advance ->
                store.advance(dao, account, MdSyncStream.POSITIONS, advance, now())
            }
            // Read back rather than counted: the staging table is the answer to
            // "what is still owed", and a sum of the branches above is only a
            // prediction of it.
            MdReceiveReport(
                applied = applied,
                staged = dao.eventCount(account),
                seen = fresh,
                highWater = page.advanceTo ?: -1,
                hasMore = page.continues,
                degraded = degraded,
                unplaceable = store.eventCount(account, MdSyncEvent.REASON_UNPLACEABLE),
            )
        }
        if (moved.isNotEmpty()) afterCommit(moved)
        return report
    }

    /**
     * Retries what was staged, outside a page.
     *
     * Called after an import rather than on a timer: the events were waiting
     * for exactly this, and a pass over a few rows costs nothing.
     */
    suspend fun drain(account: String): MdReceiveReport {
        val moved = mutableSetOf<String>()
        val report = store.inTransaction { dao ->
            val drained = drainLocked(dao, account, moved)
            MdReceiveReport(
                applied = drained.applied,
                staged = drained.remaining,
                seen = drained.attempted,
                highWater = -1,
                hasMore = false,
                degraded = drained.degraded,
                unplaceable = store.eventCount(account, MdSyncEvent.REASON_UNPLACEABLE),
            )
        }
        if (moved.isNotEmpty()) afterCommit(moved)
        return report
    }

    /**
     * The retry itself, inside a transaction the caller already holds.
     *
     * Returns the works that are still stuck. A work is stuck when its oldest
     * event could not be applied — the caller must not skip past it, because
     * positions are a sequence and the newest one is not the one to keep.
     */
    private suspend fun drainLocked(
        dao: MdSyncDao,
        account: String,
        moved: MutableSet<String> = mutableSetOf(),
    ): Drained {
        val waiting = (
            store.events(account, MdSyncStream.POSITIONS, MdSyncEvent.REASON_UNBOUND) +
                store.events(account, MdSyncStream.POSITIONS, MdSyncEvent.REASON_PENDING)
            ).sortedBy { it.seq }
        var applied = 0
        var degraded = 0
        val blocked = mutableSetOf<String>()
        val nowMs = now()
        for (event in waiting) {
            if (event.workId in blocked) continue
            val bookId = bind(event.workId) ?: run {
                blocked += event.workId
                continue
            }
            when (val outcome = apply(event, bookId)) {
                MdApplyOutcome.Done -> {
                    store.drop(dao, event)
                    applied++
                    moved += bookId
                }
                is MdApplyOutcome.Unplaceable -> {
                    if (downgrade(dao, event, outcome.reason)) {
                        degraded++
                    } else {
                        blocked += event.workId
                    }
                }
                MdApplyOutcome.Retry -> {
                    // Only a row that was already pending when it failed ages
                    // out. An `unbound` row that meets its book and still hits
                    // the book-row race waits with no clock.
                    val stuck = event.reason == MdSyncEvent.REASON_PENDING &&
                        nowMs - event.receivedAt >= STUCK_DAYS_MS
                    if (stuck && downgrade(dao, event, MdUnplaceableReason.StuckAge)) {
                        degraded++
                    } else {
                        blocked += event.workId
                    }
                }
                // A status debt must not hold a page turn or its own echo
                // behind it. A later accepted status will supersede it by seq.
                MdApplyOutcome.DeferredStatus -> Unit
            }
        }
        return Drained(
            applied = applied,
            remaining = waiting.count { it.workId in blocked } ,
            blocked = blocked,
            attempted = waiting.size,
            degraded = degraded,
        )
    }

    /**
     * Marks [event] unplaceable in the same transaction and logs exactly one
     * line when the row actually changed. A row that was already rewritten is
     * not counted or logged again.
     */
    private suspend fun downgrade(
        dao: MdSyncDao,
        event: MdSyncEvent,
        reason: MdUnplaceableReason,
    ): Boolean {
        val marked = store.markReason(dao, event, MdSyncEvent.REASON_UNPLACEABLE)
        if (marked) logMdPositionDowngrade(event, reason)
        return marked
    }

    /**
     * The answer to `410 resync_required`.
     *
     * The cursor is not rewind to zero on its own — that would re-read the
     * account's whole retained history and re-apply what the snapshot is about
     * to settle. It is parked at zero and the caller fetches `/v1/heads`, whose
     * `snapshot_seq` becomes the new starting point through `establish`.
     */
    suspend fun resyncRequired(account: String) {
        store.forgetCursor(account, MdSyncStream.POSITIONS)
    }

    /** Records a work's own seed mark, e.g. after its download was removed. */
    suspend fun forgetWork(account: String, workId: String) {
        store.forgetWork(account, workId, MdSyncStore.SEED_DOWNLOAD_REMOVED, now())
    }

    /** Signs an account out of the Markdown feed entirely. */
    suspend fun forgetAccount(account: String) = store.forgetAccount(account)

    private data class Drained(
        val applied: Int,
        /** Events still waiting, for the report. */
        val remaining: Int,
        /** Works whose next event must not be applied yet. */
        val blocked: Set<String>,
        val attempted: Int,
        /** Staged rows this drain marked unplaceable. */
        val degraded: Int,
    )
}

/**
 * What one pass did, in the terms a caller can act on.
 *
 * [applied] is how many events left the staging table, [staged] how many are
 * still there, [seen] how many new rows this pass created. A negative
 * [highWater] means "unchanged": a drain moves no cursor.
 *
 * [degraded] is how many staged rows this pass marked `unplaceable`;
 * [unplaceable] is how many rows of the account currently carry that reason
 * (a stock read back from the table, not a sum of the pass).
 */
data class MdReceiveReport(
    val applied: Int,
    val staged: Int,
    val seen: Int,
    val highWater: Long,
    val hasMore: Boolean,
    val degraded: Int = 0,
    val unplaceable: Int = 0,
)
