package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdLocatorCodec
import com.chmouel.liseur.data.markdown.MdProgress
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdShelfProjection
import com.chmouel.liseur.data.markdown.MdSyncEvent
import com.chmouel.liseur.domain.ReadingStatusChoice
import org.json.JSONObject

/**
 * Why a position or status act cannot be placed in this copy of the book.
 *
 * The first three are terminal for this build: retrying cannot change the
 * answer. [StuckAge] is produced only by the receiver, when a retryable event
 * has waited out its budget.
 */
enum class MdUnplaceableReason(val wire: String) {
    /** The locator names a chapter this copy of the book does not have. */
    ChapterMissing("chapter_missing"),

    /** The status act carries a choice this build does not know. */
    UnknownStatus("unknown_status"),

    /** The locator is not one this build can decode. */
    LocatorUnreadable("locator_unreadable"),

    /** A retryable event stayed unapplicable past the waiting budget. */
    StuckAge("stuck_age"),
}

/** The three answers [MdPositionApply.apply] can give for one event. */
sealed interface MdApplyOutcome {
    /**
     * The record is finished with: the position landed, or was deliberately
     * not landed (our own echo, older than the local place, unreadable time).
     */
    data object Done : MdApplyOutcome

    /** The book row is not there right now; try again on a later pass. */
    data object Retry : MdApplyOutcome

    /** This copy of the book cannot place the event; keep it, stop blocking. */
    data class Unplaceable(val reason: MdUnplaceableReason) : MdApplyOutcome
}

/**
 * Puts a position that arrived from another device where this device reads
 * positions from.
 *
 * `md_progress` is the book's place: the reader opens there, the shelf shows
 * the fraction, and the next push sends it back out. So this writes it and
 * nothing else — the shelf projection happens after the transaction commits,
 * from the same row ([com.chmouel.liseur.data.markdown.MdShelfProjection]).
 *
 * Two positions arriving out of order is normal: the feed is per account and
 * two devices push independently. The rule is the sender's `client_ts`, and the
 * comparison is against what is stored — a replayed event that is not newer
 * than the local place leaves it alone. That is what keeps a device from being
 * sent back in time by its own history.
 */
class MdPositionApply(
    private val md: MdDatabase,
    /**
     * Where a status act lands. It is the main database, so this write is not
     * in the same transaction as the event — see [applyStatus] for why that is
     * safe here.
     */
    private val library: LiseurDatabase,
    /** The server's name for this device, so an echo of our own op is recognised. */
    private val deviceKey: String?,
) {

    /**
     * Applies [event] to the book [bookId] and says whether the record is
     * finished with, can be retried, or cannot be placed by this copy.
     *
     * [MdApplyOutcome.Retry] is the book row's race: the shelf still names a
     * book whose `md_book` row is gone. Waiting is right because the payload is
     * what makes the event applicable later.
     *
     * [MdApplyOutcome.Unplaceable] is terminal for this build: the locator is
     * not one this build reads, the chapter it names is not in this copy (a
     * different version, a partial one), or a status act carries a choice this
     * build does not know. The payload is kept so a later build can honour it.
     *
     * [MdApplyOutcome.Done] also covers events deliberately not landed: our
     * own op read back off the feed, a replay older than the local place, and
     * a payload with no readable time.
     */
    suspend fun apply(event: MdSyncEvent, bookId: String): MdApplyOutcome {
        if (event.kind == MdSyncEvent.KIND_STATUS) return applyStatus(event, bookId)
        val op = runCatching { JSONObject(event.payload) }.getOrNull() ?: return MdApplyOutcome.Done
        if (!op.has("client_ts")) return MdApplyOutcome.Done
        val clientTs = SyncOps.parseTime(op.optString("client_ts")) ?: return MdApplyOutcome.Done
        // A payload whose time cannot be read is not landed: writing it would
        // stamp `updated_at` with 1970, and every later position would then
        // look newer and overwrite the reader's place for ever.
        if (clientTs <= 0L) return MdApplyOutcome.Done
        val sender = op.optString("device_id").takeIf { it.isNotEmpty() }
        // Our own op, read back off the feed. The place it describes is already
        // here — this device is where it came from — and writing it back would
        // move `updated_at` for no reason.
        if (sender != null && deviceKey != null && sender == deviceKey) return MdApplyOutcome.Done

        val locator = MdLocatorCodec.decode(
            op.opt("locator")?.let { if (it is String) it else it.toString() },
        ) ?: return MdApplyOutcome.Unplaceable(MdUnplaceableReason.LocatorUnreadable)

        // The book is the foreign key `md_progress` points at, and it lives in
        // the other database: a book deleted between the binding lookup and
        // here would make the upsert throw, which would roll back the whole
        // page and leave the cursor unable to move. Asked inside the same
        // transaction as the write, so nothing can slip in between.
        if (md.books().get(bookId) == null) return MdApplyOutcome.Retry
        val chapter = md.chapters().byIdent(bookId, locator.path)
            ?: return MdApplyOutcome.Unplaceable(MdUnplaceableReason.ChapterMissing)
        val current = md.progress().get(bookId)
        if (current != null && current.updatedAt >= clientTs) {
            // Older than what is here, or the same revision replayed: either
            // way the local place is the newer thought and stays.
            return MdApplyOutcome.Done
        }
        md.progress().upsert(
            MdProgress(
                bookId = bookId,
                chapterId = chapter.chapterId,
                anchor = locator.anchor,
                // The sender's clock, not this one's: the next comparison is
                // between two senders' clocks, and a local "now" in a column
                // other devices compare against would win forever.
                updatedAt = clientTs,
                selector = locator.selector,
                quoteBefore = locator.quote?.before,
                quoteHighlight = locator.quote?.highlight,
                quoteAfter = locator.quote?.after,
            ),
        )
        return MdApplyOutcome.Done
    }

    /**
     * Lands an explicit status act on the shelf.
     *
     * Written straight to the main database rather than through the staging
     * table's transaction, because the shelf is the only place a status lives:
     * there is nothing to write in `mdbooks` first. That means a crash between
     * the two could leave the choice landed and the event still queued — and
     * the retry lands the same choice again, which is why this is idempotent
     * by construction rather than by bookkeeping.
     *
     * The guard is the same one positions use: an act older than what the row
     * already recorded is a replay, and a replay must not un-pause a book the
     * reader has since resumed.
     */
    private suspend fun applyStatus(event: MdSyncEvent, bookId: String): MdApplyOutcome {
        val op = runCatching { JSONObject(event.payload) }.getOrNull() ?: return MdApplyOutcome.Done
        val raw = op.optString("reading_status").takeIf { it.isNotEmpty() } ?: return MdApplyOutcome.Done
        // A choice this build does not know is kept, not guessed at: it may be
        // one a later version can honour, and the payload is the only copy.
        val choice = ReadingStatusChoice.fromWire(raw)
            ?: return MdApplyOutcome.Unplaceable(MdUnplaceableReason.UnknownStatus)
        val sender = op.optString("device_id").takeIf { it.isNotEmpty() }
        if (sender != null && deviceKey != null && sender == deviceKey) return MdApplyOutcome.Done
        val clientTs = SyncOps.parseTime(op.optString("client_ts")) ?: return MdApplyOutcome.Done
        if (clientTs <= 0L) return MdApplyOutcome.Done

        val current = library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))
        // No row yet is not a reason to drop a choice: "want to read" is made
        // about books that have never been opened. Only a row that is newer
        // means this act has already been superseded.
        if (current != null && current.updatedAt >= clientTs) return MdApplyOutcome.Done
        MdShelfProjection.applyStatus(library, bookId, choice, at = clientTs)
        return MdApplyOutcome.Done
    }
}
