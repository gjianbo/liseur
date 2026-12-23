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

/** Last applied status act of one account's work, ordered by the server. */
@Entity(tableName = "md_sync_status", primaryKeys = ["account_key", "work_id"])
data class MdSyncStatus(
    @ColumnInfo(name = "account_key") val accountKey: String,
    @ColumnInfo(name = "work_id") val workId: String,
    @ColumnInfo(name = "book_id") val bookId: String,
    val seq: Long,
)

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
 * What this device last settled with the server for one book.
 *
 * A push is idempotent — the op id is derived from the revision — so this is
 * not correctness, it is not asking the server to compare a payload it has
 * already accepted on every run. It also answers "is anything owed?" without a
 * request, which is what lets a quiet run cost nothing.
 *
 * [state] keeps three answers apart that used to share one shape:
 * [STATE_CONFIRMED] means the server answered `applied` or `duplicate` for
 * [opId]; [STATE_SEEDED] is the baseline marker planted for a book the snapshot
 * already described, which confirms nothing; [STATE_CONFLICT] is the server
 * refusing this exact op, which must not be retried byte for byte.
 */
@Entity(tableName = "md_sync_pushed", primaryKeys = ["account_key", "book_id"])
data class MdSyncPushed(
    @ColumnInfo(name = "account_key") val accountKey: String,
    @ColumnInfo(name = "book_id") val bookId: String,
    /** The `updated_at` of the `md_progress` row that was sent. */
    val revision: Long,
    @ColumnInfo(name = "pushed_at") val pushedAt: Long,
    /** The `op_id` the server answered for, empty for a seeded or migrated row. */
    @ColumnInfo(name = "op_id") val opId: String = "",
    val state: String = STATE_CONFIRMED,
) {
    companion object {
        const val STATE_CONFIRMED = "confirmed"
        const val STATE_SEEDED = "seeded"
        const val STATE_CONFLICT = "conflict"
        const val STATE_RETRY = "retry"
    }
}

/**
 * An account whose Markdown progress baseline has been rebuilt.
 *
 * Written only after a `/v1/heads` snapshot was applied successfully. An
 * account with a cursor but no row here predates the rebuild upgrade and is
 * owed one full baseline read before its cursor is trusted again.
 */
@Entity(tableName = "md_sync_baseline", primaryKeys = ["account_key"])
data class MdSyncBaseline(
    @ColumnInfo(name = "account_key") val accountKey: String,
    @ColumnInfo(name = "rebuilt_at") val rebuiltAt: Long,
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


/**
 * A Markdown bundle a catalog refresh saw but has not yet handed to a
 * downloader that accepted it. Account-scoped, written in the same step as
 * the candidates are reconciled so a process death between refresh and
 * enqueue does not forget them.
 */
@Entity(tableName = "md_download_candidate", primaryKeys = ["account_key", "remote_id"])
data class MdDownloadCandidate(
    @ColumnInfo(name = "account_key") val accountKey: String,
    @ColumnInfo(name = "remote_id") val remoteId: String,
    val sha256: String?,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long?,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** A positive [requestedAt] records a completed catalog walk; zero is the legacy rescan marker. */
@Entity(tableName = "md_catalog_rescan", primaryKeys = ["account_key"])
data class MdCatalogRescan(
    @ColumnInfo(name = "account_key") val accountKey: String,
    @ColumnInfo(name = "requested_at") val requestedAt: Long,
)
