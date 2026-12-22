package com.chmouel.liseur.data.markdown

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.withTransaction

/**
 * What this device still owes the account's Markdown sync: where it got to, and
 * which events it has not applied yet.
 *
 * These live in `mdbooks.db` and not in the main database on purpose (ADR 85).
 * A received event has to be stored, applied and the cursor advanced as one
 * step; if the cursor were in `liseur.db` and the applied position in
 * `mdbooks.db`, no transaction could cover both — a crash between them either
 * loses an event or replays one. Here it is one file, so the commit is one
 * commit.
 *
 * The main database holds no Markdown sync state at all, which is also what
 * keeps the fork's promise not to touch upstream's schema.
 */
@Entity(tableName = "md_sync_cursor", primaryKeys = ["account_key", "stream"])
data class MdSyncCursor(
    @ColumnInfo(name = "account_key") val accountKey: String,
    /** [MdSyncStream.wire]; one cursor per stream because they compact apart. */
    val stream: String,
    /** The highest `seq` this device has read. */
    val seq: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * One event received and not yet finished with.
 *
 * A record is deleted when it has been applied; what remains is exactly the
 * work still owed. Three reasons to keep one: the work has no book on this
 * device yet ([MdSyncEvent.REASON_UNBOUND]), it is bound to something this
 * build cannot apply ([MdSyncEvent.REASON_UNSUPPORTED]), or this copy of the
 * book cannot place it ([MdSyncEvent.REASON_UNPLACEABLE]) — and either way the
 * payload is kept verbatim so a later build can finish the job instead of
 * asking the server again.
 */
@Entity(
    tableName = "md_sync_event",
    primaryKeys = ["account_key", "stream", "seq"],
    indices = [
        Index(value = ["account_key", "stream", "work_id"]),
        Index(value = ["account_key", "received_at"]),
    ],
)
data class MdSyncEvent(
    @ColumnInfo(name = "account_key") val accountKey: String,
    val stream: String,
    val seq: Long,
    @ColumnInfo(name = "work_id") val workId: String,
    /** The sender's `op_id`, so a replay can be recognised without re-reading the payload. */
    @ColumnInfo(name = "op_id") val opId: String,
    /** [MdSyncEvent.KIND_POSITION] or [MdSyncEvent.KIND_STATUS]. */
    val kind: String,
    /** The op, as the server sent it: replayed, never rewritten. */
    val payload: String,
    /** Why this is still here; see the constants. */
    val reason: String,
    @ColumnInfo(name = "received_at") val receivedAt: Long,
) {
    companion object {
        const val KIND_POSITION = "position"
        const val KIND_STATUS = "status"

        /** The work has no Markdown book on this device; a later download will apply it. */
        const val REASON_UNBOUND = "unbound"

        /** The book is here, but applying the event did not finish. Retried, not lost. */
        const val REASON_PENDING = "pending"

        /** The payload is not something this build knows how to place. */
        const val REASON_UNSUPPORTED = "unsupported"

        /**
         * The book is here, but this copy or build cannot place the event
         * (missing chapter, unknown status, unreadable locator, or a retry
         * that waited out the waiting budget). Kept verbatim, never retried by this
         * build, and never blocking the work's later events.
         */
        const val REASON_UNPLACEABLE = "unplaceable"
    }
}

/**
 * The last revision of a book this device sent out.
 *
 * A push is idempotent — the op id is derived from the revision — so this is
 * not correctness, it is not asking the server to compare a payload it has
 * already accepted on every run. It also answers "is anything owed?" without a
 * request, which is what lets a quiet run cost nothing.
 */
@Entity(tableName = "md_sync_pushed", primaryKeys = ["account_key", "book_id"])
data class MdSyncPushed(
    @ColumnInfo(name = "account_key") val accountKey: String,
    @ColumnInfo(name = "book_id") val bookId: String,
    /** The `updated_at` of the `md_progress` row that was sent. */
    val revision: Long,
    @ColumnInfo(name = "pushed_at") val pushedAt: Long,
)

/**
 * A work whose full history this device should re-read rather than trust.
 *
 * Written when a payload is dropped for space, when a book's download is
 * removed, and when the server says the cursor is below its compaction horizon.
 * Reading the work's head (`/v1/works/{id}/positions`) is the only way back:
 * the incremental feed no longer holds the op that got away.
 */
@Entity(tableName = "md_sync_seed", primaryKeys = ["account_key", "work_id"])
data class MdSyncSeed(
    @ColumnInfo(name = "account_key") val accountKey: String,
    @ColumnInfo(name = "work_id") val workId: String,
    val reason: String,
    @ColumnInfo(name = "requested_at") val requestedAt: Long,
)
