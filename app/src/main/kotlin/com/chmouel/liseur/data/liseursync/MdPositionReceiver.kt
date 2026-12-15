package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.markdown.MdSyncDao
import com.chmouel.liseur.data.markdown.MdSyncEvent
import com.chmouel.liseur.data.markdown.MdSyncStore
import com.chmouel.liseur.data.markdown.MdSyncStream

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
    private val apply: suspend (event: MdSyncEvent, bookId: String) -> Boolean,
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
                if (apply(event, bookId)) {
                    store.drop(dao, event)
                    applied++
                    moved += bookId
                }
            }

            store.prune(dao, account, now())
            store.advance(dao, account, MdSyncStream.POSITIONS, page.highWater, now())
            // Read back rather than counted: the staging table is the answer to
            // "what is still owed", and a sum of the branches above is only a
            // prediction of it.
            MdReceiveReport(applied, dao.eventCount(account), fresh, page.highWater, page.hasMore)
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
            MdReceiveReport(drained.applied, drained.remaining, drained.attempted, -1, false)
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
        val blocked = mutableSetOf<String>()
        for (event in waiting) {
            if (event.workId in blocked) continue
            val bookId = bind(event.workId) ?: run {
                blocked += event.workId
                continue
            }
            if (apply(event, bookId)) {
                store.drop(dao, event)
                applied++
                moved += bookId
            } else {
                blocked += event.workId
            }
        }
        return Drained(
            applied = applied,
            remaining = waiting.count { it.workId in blocked } ,
            blocked = blocked,
            attempted = waiting.size,
        )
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
    )
}

/**
 * What one pass did, in the terms a caller can act on.
 *
 * [applied] is how many events left the staging table, [staged] how many are
 * still there, [seen] how many new rows this pass created. A negative
 * [highWater] means "unchanged": a drain moves no cursor.
 */
data class MdReceiveReport(
    val applied: Int,
    val staged: Int,
    val seen: Int,
    val highWater: Long,
    val hasMore: Boolean,
)
