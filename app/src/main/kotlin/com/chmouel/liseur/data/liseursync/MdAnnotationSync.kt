package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.remote.RemoteHttpFailure
import com.chmouel.liseur.data.remote.SyncFailure

import android.util.Log
import androidx.room.withTransaction
import com.chmouel.liseur.data.db.BookDao
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.WorkIdentityDao
import com.chmouel.liseur.data.markdown.MdAnnotationCursor
import com.chmouel.liseur.data.markdown.MdAnnotationStore
import com.chmouel.liseur.data.markdown.MdAnnotationWork
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdWireId
import com.chmouel.liseur.data.markdown.MdAnnotationSync as SyncRow
import com.chmouel.liseur.data.markdown.isMarkdownBook
import com.chmouel.liseur.data.remote.AccountWriteGate
import com.chmouel.liseur.data.remote.RemoteCredentials
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** A Markdown book this account can sync: the work it is bound to and the digest the server knows. */
internal data class MdWorkBinding(
    val workId: String,
    val bookId: String,
    val bookUrl: String,
    val editionSha: String,
)

/**
 * The books an account can sync here, by work id.
 *
 * Shared by the position pass and the annotation pass so both ask the same
 * question: a Markdown book is bound when it has a usable alias and a bundle
 * digest, never by guessing from its title.
 */
internal suspend fun mdWorkBindings(
    bookDao: BookDao,
    identityDao: WorkIdentityDao,
    account: String,
    onlyBookUrl: String?,
): Map<String, MdWorkBinding> {
    val books = if (onlyBookUrl == null) bookDao.allOnce() else listOfNotNull(bookDao.getByUrl(onlyBookUrl))
    val aliases = identityDao.aliasesFor(account).associateBy { it.bookUrl }
    val out = linkedMapOf<String, MdWorkBinding>()
    for (book in books) {
        if (!book.isMarkdownBook()) continue
        val alias = aliases[book.url] ?: continue
        if (!alias.usable) continue
        val digest = identityDao.fingerprint(book.url)?.sha256?.takeIf { it.isNotBlank() } ?: continue
        // A work name resolved from a catalog answer belongs to the bytes the
        // catalog described. If this device's digest says another edition,
        // the name is not a binding: using it would sync its reading into a
        // work that has none.
        val edition = alias.editionSha?.takeIf { it.isNotBlank() }
        if (edition != null && !edition.equals(digest, ignoreCase = true)) continue
        out[alias.workId] = MdWorkBinding(
            workId = alias.workId,
            bookId = book.url.removePrefix(MdShelfBridge.URL_PREFIX),
            bookUrl = book.url,
            editionSha = digest,
        )
    }
    return out
}

/** What one Markdown annotation pass managed. */
data class MdAnnotationReport(
    val pulled: Int = 0,
    val pushed: Int = 0,
    /** The feed still said `has_more` when the page budget ran out. */
    val hasMore: Boolean = false,
    /** A write or delete is still waiting for its answer. */
    val pending: Boolean = false,
    val failure: IOException? = null,
)

/**
 * Keeps Markdown highlights, paragraph notes and bookmarks in step with
 * liseur-sync's annotation API (ADR-0028).
 *
 * This is the Markdown sibling of the EPUB annotation pass, with its own state
 * in `mdbooks.db` (`md_annotation_sync`, `md_annotation_cursor`,
 * `md_annotation_work`). A round runs in the order the protocol needs:
 * settle what was in flight, read what changed, reconcile the live sets that
 * are due, offer what changed here, then send the deletions. The order is not
 * arrangement: reconciling before pushing is what keeps an edit made offline to
 * a record another device deleted months ago from landing as a create and
 * resurrecting a mark the reader threw away.
 *
 * The bytes of a push are written down before the call and replayed verbatim
 * until the server answers; nothing is queued, and what is owed is the
 * difference between the live local marks and what the server acknowledged.
 * The account's cursor advances in the same transaction as the page it
 * covers, and a page that arrives after the account has changed is not
 * written at all.
 */
class MdAnnotationSync(
    private val md: MdDatabase,
    private val library: LiseurDatabase,
    private val bookDao: BookDao,
    private val identityDao: WorkIdentityDao,
    private val deviceKey: suspend () -> String,
    private val http: LiseurSyncHttp = LiseurSyncHttp(),
    private val now: () -> Long = System::currentTimeMillis,
    /**
     * Whether the account this pass began for is still the connected one.
     * Null asks the library's stored server row, the same test the EPUB pass
     * makes; tests that do not open a server row say so here.
     */
    private val stillOurs: (suspend (String, RemoteCredentials) -> Boolean)? = null,
    /** The account switch gate: a pass started before a switch cannot write after it. */
    private val gate: AccountWriteGate? = null,
) {

    /**
     * One full pass for [accountKey].
     *
     * [onlyBookUrl] narrows the work range of reconcile, push and deletes to
     * that one book; settle, pull and the cursor stay account-wide, so a
     * book-scoped signal never strands the rest of the account.
     */
    suspend fun sync(
        baseUrl: String,
        credentials: RemoteCredentials,
        accountKey: String,
        onlyBookUrl: String? = null,
        epoch: Long = gate?.epoch() ?: 0L,
    ): MdAnnotationReport = run(baseUrl, credentials, accountKey, onlyBookUrl, settleOnly = false, epoch = epoch)

    /**
     * Replays this account's pending writes and deletes and nothing else.
     *
     * Used when nothing is bound (the shelf has no syncable Markdown book, or
     * its downloads were removed): a request already in flight still finishes
     * and lands its rev/seq, while no feed, live set or new push is started
     * and no cursor is created.
     */
    suspend fun settleOnly(
        baseUrl: String,
        credentials: RemoteCredentials,
        accountKey: String,
        epoch: Long = gate?.epoch() ?: 0L,
    ): MdAnnotationReport = run(baseUrl, credentials, accountKey, onlyBookUrl = null, settleOnly = true, epoch = epoch)

    private suspend fun run(
        baseUrl: String,
        credentials: RemoteCredentials,
        accountKey: String,
        onlyBookUrl: String?,
        settleOnly: Boolean,
        epoch: Long,
    ): MdAnnotationReport {
        val device = runCatching { deviceKey() }.getOrNull()?.takeIf { it.isNotBlank() }
        val all = mdWorkBindings(bookDao, identityDao, accountKey, null)
        val state = State(
            baseUrl = baseUrl,
            credentials = credentials,
            accountKey = accountKey,
            store = MdAnnotationStore(md),
            at = now(),
            deviceKey = device,
            bindings = all,
            writeEpoch = epoch,
        )
        state.wireKey = device
        state.reconcileBudget = MAX_RECONCILES_PER_RUN
        if (!stillOurs(state)) return report(state)
        settle(state)
        if (settleOnly || state.unreachable || all.isEmpty() || !stillOurs(state)) return report(state)
        pull(state)
        if (state.unreachable || !stillOurs(state)) return report(state)
        val scope = if (onlyBookUrl == null) all else all.filterValues { it.bookUrl == onlyBookUrl }
        if (scope.isEmpty()) return report(state)
        reconcile(state, scope)
        if (state.unreachable || !stillOurs(state)) return report(state)
        push(state, scope)
        if (state.unreachable || !stillOurs(state)) return report(state)
        deletes(state, scope)
        return report(state)
    }

    private suspend fun report(state: State): MdAnnotationReport = MdAnnotationReport(
        pulled = state.pulled,
        pushed = state.pushed,
        // Either the feed still has pages or a work was left out of its
        // reconcile budget: both mean there is work this pass could do again
        // straight away, and neither is a network failure.
        hasMore = state.hasMore || state.reconcileDeferred,
        pending = state.store.pending(state.accountKey).isNotEmpty(),
        failure = state.failure,
    )

    // -- State of one pass -------------------------------------------------

    private class State(
        val baseUrl: String,
        val credentials: RemoteCredentials,
        val accountKey: String,
        val store: MdAnnotationStore,
        val at: Long,
        val deviceKey: String?,
        val bindings: Map<String, MdWorkBinding>,
        val writeEpoch: Long,
    ) {
        var wireKey: String? = null
        var pulled = 0
        var pushed = 0
        var hasMore = false
        /** A due reconcile was skipped because the round's budget was spent. */
        var reconcileDeferred = false
        var failure: IOException? = null
        val unreachable: Boolean get() = failure != null
        var reconcileBudget = 0
        val agreed = mutableSetOf<String>()
        val seen = mutableSetOf<String>()
        val reconciledThisRound = mutableSetOf<String>()
        val chapters = mutableMapOf<String, List<MdChapter>>()
    }

    private sealed interface LocalMark {
        val bookId: String
        val wireId: String?
        val chapterId: String
        val chapterPath: String?
        val ownerAccount: String?

        data class Note(val note: MdNote) : LocalMark {
            override val bookId: String get() = note.bookId
            override val wireId: String? get() = note.wireId
            override val chapterId: String get() = note.chapterId
            override val chapterPath: String? get() = note.chapterPath
            override val ownerAccount: String? get() = note.ownerAccount
        }

        data class Bookmark(val bookmark: MdBookmark) : LocalMark {
            override val bookId: String get() = bookmark.bookId
            override val wireId: String? get() = bookmark.wireId
            override val chapterId: String get() = bookmark.chapterId
            override val chapterPath: String? get() = bookmark.chapterPath
            override val ownerAccount: String? get() = bookmark.ownerAccount
        }
    }

    /**
     * Runs one landing transaction under the same account gate the switch
     * takes. A pass whose epoch went stale commits nothing, outside the
     * gate's mutex; the outer `stillOurs` stays as a second answer for
     * callers that have no gate wired (tests).
     */
    private suspend fun accountTx(state: State, block: suspend () -> Unit) {
        val g = gate
        if (g == null) {
            md.withTransaction { block() }
            return
        }
        g.writing(state.writeEpoch) { md.withTransaction { block() } }
    }

    /** A mark takes part in [account]'s pass when it belongs to it or is unowned. */
    private fun LocalMark.visibleTo(account: String): Boolean =
        ownerAccount == null || ownerAccount == account

    private suspend fun stillOurs(state: State): Boolean {
        // Same-account reconnect keeps the account key and credentials-looking
        // row shape, so the epoch captured at the start of the pass is the
        // only answer that distinguishes the old session from the new one.
        val g = gate
        if (g != null && g.epoch() != state.writeEpoch) return false
        val override = stillOurs
        if (override != null) return override(state.accountKey, state.credentials)
        val connected = library.remoteServerDao().get() ?: return false
        return connected.accountKey == state.accountKey && connected.credentials == state.credentials
    }

    private suspend fun chaptersOf(state: State, bookId: String): List<MdChapter> =
        state.chapters.getOrPut(bookId) { md.chapters().list(bookId) }

    private suspend fun localOf(state: State, wireId: String): LocalMark? {
        md.notes().byWireIdForAccount(wireId, state.accountKey).firstOrNull()?.let { return LocalMark.Note(it) }
        md.bookmarks().byWireIdForAccount(wireId, state.accountKey).firstOrNull()?.let {
            return LocalMark.Bookmark(it)
        }
        return null
    }

    private fun markTime(mark: LocalMark): Long = when (mark) {
        is LocalMark.Note -> mark.note.updatedAt
        is LocalMark.Bookmark -> mark.bookmark.createdAt
    }

    private suspend fun deleteLocal(state: State, wireId: String) {
        md.notes().byWireIdForAccount(wireId, state.accountKey).forEach { md.notes().delete(it.noteId) }
        md.bookmarks().byWireIdForAccount(wireId, state.accountKey).forEach {
            md.bookmarks().deleteById(it.bookmarkId)
        }
    }

    private suspend fun upsertLocal(state: State, mark: LocalMark) {
        when (mark) {
            is LocalMark.Note -> md.notes().upsert(mark.note)
            is LocalMark.Bookmark -> md.bookmarks().upsert(mark.bookmark)
        }
    }

    /** Writes [state]'s account onto an unowned row; an owned row keeps its owner. */
    private suspend fun claimOwner(state: State, mark: LocalMark) {
        when (mark) {
            is LocalMark.Note -> md.notes().setOwnerIfUnset(mark.note.noteId, state.accountKey)
            is LocalMark.Bookmark -> md.bookmarks().setOwnerIfUnset(mark.bookmark.bookmarkId, state.accountKey)
        }
    }

    private suspend fun localMarks(state: State, bookId: String): List<LocalMark> =
        md.notes().listVisible(bookId, state.accountKey).map { LocalMark.Note(it) } +
            md.bookmarks().listVisible(bookId, state.accountKey).map { LocalMark.Bookmark(it) }

    private fun chapterIndex(chapters: List<MdChapter>, chapterId: String): Int {
        val found = chapters.indexOfFirst { it.chapterId == chapterId }
        return if (found < 0) 0 else found
    }

    /**
     * The content fingerprint of [mark] as it stands on this device.
     *
     * Null when the book has no chapter rows right now (its download was
     * removed): progression cannot be computed without a chapter count, so
     * comparing would say every row had changed and would push a different
     * payload back. Such rows are neither dirty nor offered.
     */
    private fun localFingerprint(mark: LocalMark, workId: String, chapters: List<MdChapter>): String? {
        if (chapters.isEmpty()) return null
        val index = chapterIndex(chapters, mark.chapterId)
        return when (mark) {
            is LocalMark.Note -> MdAnnotationWire.fingerprint(mark.note, workId, index, chapters.size)
            is LocalMark.Bookmark -> MdAnnotationWire.fingerprint(mark.bookmark, workId, index, chapters.size)
        }
    }

    private suspend fun dirty(state: State, row: SyncRow, local: LocalMark?): Boolean {
        if (local == null) return row.rev >= 1
        val chapters = chaptersOf(state, local.bookId)
        val fp = localFingerprint(local, row.workId, chapters) ?: return false
        return fp != row.ackedFingerprint
    }

    private fun SyncRow.clearPendingLocal(rejected: String? = null): SyncRow = copy(
        pendingKind = null,
        pendingJson = null,
        pendingRev = 0,
        pendingFingerprint = null,
        rejectedFingerprint = rejected,
    )

    private fun sameRequest(row: SyncRow, sent: SyncRow): Boolean =
        row.pendingKind == sent.pendingKind &&
            row.pendingRev == sent.pendingRev &&
            row.pendingFingerprint == sent.pendingFingerprint &&
            row.pendingJson == sent.pendingJson

    // -- 0. Settle ---------------------------------------------------------

    private suspend fun settle(state: State) {
        val pending = state.store.pending(state.accountKey)
            .sortedWith(compareBy({ it.updatedAt }, { it.wireId }))
        if (pending.isEmpty()) return
        val writes = pending.filter { it.pendingKind == SyncRow.PENDING_WRITE && it.pendingJson != null }
        for (batch in writes.chunked(MdAnnotationWire.MAX_BATCH)) {
            if (state.unreachable || !stillOurs(state)) return
            if (!postSplitting(state, batch)) return
        }
        for (row in pending.filter { it.pendingKind == SyncRow.PENDING_DELETE }) {
            if (state.unreachable || !stillOurs(state)) return
            val current = state.store.row(state.accountKey, row.wireId) ?: continue
            if (current.pendingKind != SyncRow.PENDING_DELETE) continue
            sendDelete(state, current, current.pendingRev)
        }
    }

    private sealed interface Answer {
        data class Results(val results: JSONArray) : Answer

        data object BatchRefused : Answer

        data object Unreachable : Answer
    }

    private suspend fun postBatch(state: State, body: String): Answer {
        if (!stillOurs(state)) return Answer.Unreachable
        return try {
            val answer = http.postRaw(
                LiseurSyncApi.url(state.baseUrl, LiseurSyncApi.ANNOTATIONS),
                state.credentials,
                body,
                expected = setOf(LiseurSyncHttp.BAD_REQUEST, LiseurSyncHttp.TOO_LARGE),
            )
            Answer.Results(answer.optJSONArray("results") ?: JSONArray())
        } catch (refused: LiseurSyncRejection) {
            Log.i(TAG, "The server would not take the annotation batch: ${refused.error}")
            Answer.BatchRefused
        } catch (e: IOException) {
            Log.i(TAG, "Could not send Markdown annotations", e)
            state.failure = e
            Answer.Unreachable
        }
    }

    private suspend fun postSplitting(state: State, batch: List<SyncRow>): Boolean {
        if (batch.isEmpty()) return true
        val body = MdAnnotationWire.batchBodyOf(batch.map { it.pendingJson!! })
        return when (val answer = postBatch(state, body)) {
            is Answer.Results -> {
                state.pushed += applyResults(state, batch, answer.results)
                true
            }

            Answer.Unreachable -> false

            Answer.BatchRefused -> {
                if (batch.size == 1) {
                    accountTx(state) {
                        if (!stillOurs(state)) return@accountTx
                        val sent = batch[0]
                        val stored = state.store.row(state.accountKey, sent.wireId) ?: return@accountTx
                        val row = stored.takeIf { sameRequest(it, sent) } ?: return@accountTx
                        state.store.put(
                            row.clearPendingLocal(rejected = row.pendingFingerprint).copy(updatedAt = now()),
                        )
                    }
                    true
                } else {
                    val half = batch.size / 2
                    postSplitting(state, batch.take(half)) && postSplitting(state, batch.drop(half))
                }
            }
        }
    }

    private suspend fun applyResults(state: State, rows: List<SyncRow>, results: JSONArray): Int {
        val byId = rows.associateBy { it.wireId }
        var settled = 0
        accountTx(state) {
            if (!stillOurs(state)) return@accountTx
            for (i in 0 until results.length()) {
                val result = results.optJSONObject(i) ?: continue
                val sent = byId[result.optString("id")] ?: continue
                val stored = state.store.row(state.accountKey, sent.wireId) ?: continue
                val row = stored.takeIf { sameRequest(it, sent) } ?: continue
                if (applyResult(state, row, result)) settled++
            }
        }
        return settled
    }

    private suspend fun applyResult(state: State, row: SyncRow, result: JSONObject): Boolean =
        when (result.optString("status")) {
            "applied", "duplicate" -> {
                state.store.put(
                    row.copy(
                        rev = result.optLong("rev", row.rev),
                        seq = result.optLong("seq", row.seq),
                        // What the server holds is what was sent, whatever the
                        // reader did meanwhile: a changed local mark now reads
                        // dirty and goes next round at the rev just learned.
                        ackedFingerprint = row.pendingFingerprint,
                        pendingKind = null,
                        pendingJson = null,
                        pendingRev = 0,
                        pendingFingerprint = null,
                        rejectedFingerprint = null,
                        retryNotBefore = 0,
                        updatedAt = now(),
                    ),
                )
                true
            }

            "conflict" -> conflict(state, row, result.optJSONObject("server"))

            "invalid" -> {
                invalid(state, row, result.optString("reason"))
                false
            }

            else -> false
        }

    private suspend fun stillSaying(state: State, row: SyncRow): Boolean {
        val local = localOf(state, row.wireId) ?: return false
        val workId = row.workId
        val bookId = state.bindings[workId]?.bookId ?: row.bookId
        val fp = localFingerprint(local, workId, chaptersOf(state, bookId)) ?: return false
        return fp == row.pendingFingerprint
    }

    private suspend fun conflict(state: State, row: SyncRow, serverCopy: JSONObject?): Boolean {
        val outcome = serverCopy?.let { MdAnnotationWire.record(it) }
        val record = (outcome as? MdAnnotationWire.RecordOutcome.Accepted)?.record
        if (record == null) {
            Log.i(TAG, "Unreadable conflict for ${row.wireId}")
            state.store.put(row.clearPendingLocal(rejected = row.pendingFingerprint).copy(updatedAt = now()))
            return true
        }
        if (record.deleted) {
            // Nothing left here (the reader deleted it while the write was in
            // flight) or still exactly what was sent: neither is a newer word
            // worth reviving, so the tombstone wins and the row goes too.
            if (stillSaying(state, row) || localOf(state, row.wireId) == null) {
                deleteLocal(state, row.wireId)
                state.store.remove(state.accountKey, row.wireId)
            } else {
                // Written again since the request left. Keeping the tombstone's
                // rev lets the next push be the deliberate revival it is,
                // rather than a create at rev 0 that the tombstone refuses.
                state.store.put(
                    row.clearPendingLocal().copy(
                        rev = record.rev,
                        seq = record.seq,
                        ackedFingerprint = null,
                        updatedAt = now(),
                    ),
                )
            }
            return true
        }
        if (MdAnnotationWire.sameContent(row.pendingJson, record)) {
            // Ours after all, stamped with a device name that has since
            // changed: take the rev and leave the reader's words alone.
            state.store.put(
                row.clearPendingLocal().copy(
                    rev = record.rev,
                    seq = record.seq,
                    ackedFingerprint = row.pendingFingerprint,
                    updatedAt = now(),
                ),
            )
            return true
        }
        val workId = record.workId ?: return false
        val binding = state.bindings[workId] ?: syntheticBinding(state, row, workId) ?: return false
        val existing = localOf(state, row.wireId)
        val landed = landedMark(state, record, binding, existing) ?: return false
        val newer = !stillSaying(state, row)
        if (!newer) upsertLocal(state, landed)
        val fp = localFingerprint(landed, workId, chaptersOf(state, binding.bookId))
        state.store.put(
            row.clearPendingLocal().copy(
                bookId = binding.bookId,
                workId = workId,
                rev = record.rev,
                seq = record.seq,
                ackedFingerprint = fp,
                updatedAt = now(),
            ),
        )
        return true
    }

    /**
     * A binding for a conflict whose work moved, when the row itself still
     * names the book: the row is the only thing that remembers where the mark
     * lived, so a work id the aliases no longer carry can still be settled
     * against the book the row was written for.
     */
    private fun syntheticBinding(state: State, row: SyncRow, workId: String): MdWorkBinding? {
        if (workId != row.workId) return null
        return MdWorkBinding(workId = workId, bookId = row.bookId, bookUrl = "", editionSha = "")
    }

    private suspend fun invalid(state: State, row: SyncRow, reason: String) {
        Log.i(TAG, "Server would not take ${row.wireId}: $reason")
        when {
            reason.startsWith(REASON_UNKNOWN_WORK) || reason.startsWith(REASON_UNKNOWN_EDITION) -> {
                // The name is stale, not the mark: drop the alias so the
                // position pass resolves the book again, and keep the row
                // offerable rather than recording a permanent refusal.
                val aliases = identityDao.aliasesFor(state.accountKey).filter { it.workId == row.workId }
                aliases.forEach { alias ->
                    identityDao.deleteAliasIfStale(alias.bookUrl, state.accountKey, row.workId)
                }
                state.store.put(row.clearPendingLocal().copy(updatedAt = now()))
            }

            reason.startsWith(REASON_CAP) || reason.startsWith(REASON_FUTURE) -> {
                state.store.put(
                    row.clearPendingLocal().copy(retryNotBefore = now() + DEFER_MS, updatedAt = now()),
                )
            }

            else -> {
                state.store.put(
                    row.clearPendingLocal(rejected = row.pendingFingerprint).copy(updatedAt = now()),
                )
            }
        }
    }

    // -- 1. Pull -----------------------------------------------------------

    private suspend fun pull(state: State) {
        val all = state.bindings
        val works = all.keys
        val cursor = state.store.cursor(state.accountKey)
        if (cursor == null || cursor.reconciledAt == 0L) {
            if (!initialize(state, all, cursor)) return
        } else {
            reconcileNewBindings(state, all)
            if (state.unreachable || !stillOurs(state)) return
        }
        var pages = 0
        while (pages < MAX_PAGES) {
            pages++
            val since = state.store.cursor(state.accountKey)?.nextSince ?: return
            if (!stillOurs(state)) return
            val page = try {
                http.readForWorks(
                    LiseurSyncApi.annotationChanges(state.baseUrl, since = since, limit = PAGE),
                    state.credentials,
                    works,
                    stillCurrent = { stillOurs(state) },
                ) ?: return
            } catch (e: IOException) {
                Log.i(TAG, "Could not read what Markdown annotations changed", e)
                state.failure = e
                return
            }
            val array = page.optJSONArray("annotations")
            val records = MdAnnotationWire.outcomes(array).mapNotNull {
                (it as? MdAnnotationWire.RecordOutcome.Accepted)?.record
            }
            val highWater = page.optLong("high_water", 0L)
            val hasMore = page.optBoolean("has_more", false)
            val reach = records.maxOfOrNull { it.seq }
            val explicitNext = if (page.has("next_since") && !page.isNull("next_since")) {
                page.optLong("next_since", -1L).takeIf { it >= 0L }
            } else {
                null
            }
            val fallback = if (hasMore) reach ?: since else maxOf(reach ?: since, highWater)
            val next = maxOf(explicitNext ?: fallback, since)
            if (hasMore && next == since) {
                state.failure = RemoteHttpFailure(SyncFailure.Malformed)
                return
            }
            if (!landPage(state, records, next, highWater)) return
            if (!hasMore) return
        }
        state.hasMore = true
    }

    /**
     * Writes one page and moves the cursor together, or writes nothing.
     *
     * Returns false when the account changed while the page was on the wire;
     * the caller stops and the cursor stays where it was.
     */
    private suspend fun landPage(state: State, records: List<MdAnnotationWire.Record>, next: Long, highWater: Long): Boolean {
        var landed = false
        accountTx(state) {
            if (!stillOurs(state)) return@accountTx
            // State, not history: an id edited twice mid-page arrives twice,
            // and the newest by seq is the one that counts.
            val newest = records.groupBy { it.id }.mapNotNull { (_, all) -> all.maxByOrNull { it.seq } }
            for (record in newest) {
                if (land(state, record, onlyWork = null)) state.pulled++
            }
            val old = state.store.cursor(state.accountKey)
            state.store.putCursor(
                MdAnnotationCursor(
                    accountKey = state.accountKey,
                    highWater = maxOf(old?.highWater ?: 0L, highWater),
                    nextSince = next,
                    reconciledAt = old?.reconciledAt ?: 0L,
                ),
            )
            landed = true
        }
        return landed
    }

    /**
     * First pass for an account with no annotation cursor: read the high
     * water, reconcile every bound work's live set, plant the cursor at the
     * high water, then let the caller read increments from there.
     */
    private suspend fun initialize(state: State, all: Map<String, MdWorkBinding>, old: MdAnnotationCursor?): Boolean {
        if (!stillOurs(state)) return false
        val probe = try {
            http.get(
                LiseurSyncApi.annotationChanges(state.baseUrl, since = 0, limit = 1),
                state.credentials,
            )
        } catch (e: IOException) {
            Log.i(TAG, "Could not read the Markdown annotation high water", e)
            state.failure = e
            return false
        }
        // Only the counter reading is taken; whatever annotations the probe
        // carried are ignored — the live sets below are the authority for
        // what stands now, and the increment covers what changes after.
        val highWater = probe.optLong("high_water", 0L)
        val at = state.at
        for (binding in all.values.sortedBy { it.workId }) {
            if (state.unreachable || !stillOurs(state)) return false
            if (state.reconcileBudget <= 0) {
                state.reconcileDeferred = true
                break
            }
            state.reconcileBudget--
            val asked = askedFor(state, binding.workId)
            val live = fetchLiveSet(state, binding) ?: continue
            if (reconcileWork(state, binding, live.records, live.present, at, asked)) {
                state.agreed += binding.workId
                state.seen += live.present
                state.reconciledThisRound += binding.workId
            }
        }
        if (state.unreachable) return false
        var initialized = false
        accountTx(state) {
            if (!stillOurs(state)) return@accountTx
            state.store.putCursor(
                MdAnnotationCursor(
                    accountKey = state.accountKey,
                    highWater = maxOf(old?.highWater ?: 0L, highWater),
                    nextSince = highWater,
                    reconciledAt = at,
                ),
            )
            initialized = true
        }
        return initialized
    }

    /**
     * A work bound after the account's cursor already exists asks its own
     * live set first: everything said about it sits behind the cursor and
     * the increment will never mention those records again.
     */
    private suspend fun reconcileNewBindings(state: State, all: Map<String, MdWorkBinding>) {
        if (!stillOurs(state)) return
        val known = state.store.works(state.accountKey).filter { it.reconciledAt > 0 }.map { it.workId }.toSet()
        val fresh = all.values.filter { it.workId !in known }.sortedBy { it.workId }
        for (binding in fresh) {
            if (state.unreachable || !stillOurs(state)) return
            if (state.reconcileBudget <= 0) {
                state.reconcileDeferred = true
                return
            }
            state.reconcileBudget--
            val asked = askedFor(state, binding.workId)
            val live = fetchLiveSet(state, binding) ?: continue
            if (reconcileWork(state, binding, live.records, live.present, state.at, asked)) {
                state.agreed += binding.workId
                state.seen += live.present
                state.reconciledThisRound += binding.workId
            }
        }
    }

    private class LiveSet(val records: List<MdAnnotationWire.Record>, val present: Set<String>)

    private suspend fun fetchLiveSet(state: State, binding: MdWorkBinding): LiveSet? {
        val page = try {
            http.get(
                LiseurSyncApi.workAnnotations(state.baseUrl, binding.workId),
                state.credentials,
                expected = setOf(LiseurSyncHttp.NOT_FOUND),
            )
        } catch (gone: LiseurSyncRejection) {
            if (gone.code == LiseurSyncHttp.NOT_FOUND) {
                Log.i(TAG, "The server no longer holds ${binding.workId}; asking for a new name")
                identityDao.deleteAliasIfStale(binding.bookUrl, state.accountKey, binding.workId)
                return null
            }
            state.failure = gone
            return null
        } catch (e: IOException) {
            Log.i(TAG, "Could not read the annotations on ${binding.workId}", e)
            state.failure = e
            return null
        }
        val array = page.optJSONArray("annotations")
        val records = MdAnnotationWire.records(array)
        val present = mutableSetOf<String>()
        if (array != null) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                if (id.isNotEmpty()) present += id
            }
        }
        records.forEach { present += it.id }
        return LiveSet(records, present)
    }

    /** When each row's local mark was last written, taken before asking the server. */
    private suspend fun askedFor(state: State, workId: String): Map<String, Long?> =
        state.store.rowsForWork(state.accountKey, workId).associate { row ->
            row.wireId to localOf(state, row.wireId)?.let { markTime(it) }
        }

    /**
     * Lands one work's live set, sweeps what the server no longer holds, and
     * records the work as reconciled — in one transaction. Returns false when
     * the account changed underneath.
     */
    private suspend fun reconcileWork(
        state: State,
        binding: MdWorkBinding,
        live: List<MdAnnotationWire.Record>,
        present: Set<String>,
        at: Long,
        asked: Map<String, Long?>,
    ): Boolean {
        var written = false
        accountTx(state) {
            if (!stillOurs(state)) return@accountTx
            for (record in live) {
                if (record.workId != null && record.workId != binding.workId) continue
                if (land(state, record, onlyWork = binding.workId)) state.pulled++
            }
            for (row in state.store.rowsForWork(state.accountKey, binding.workId)) {
                if (row.wireId in present) continue
                // Absence speaks only about what the server confirmed and
                // nothing is on its way there; a mark the reader touched while
                // the live set was in flight is not one this answer describes.
                if (row.rev < 1 || row.pending) continue
                val local = localOf(state, row.wireId)
                if (local != null && markTime(local) != asked[row.wireId]) continue
                deleteLocal(state, row.wireId)
                state.store.remove(state.accountKey, row.wireId)
            }
            state.store.putWork(MdAnnotationWork(state.accountKey, binding.workId, at))
            written = true
        }
        return written
    }

    // -- 2. Reconcile ------------------------------------------------------

    private suspend fun reconcile(state: State, scope: Map<String, MdWorkBinding>) {
        val at = state.at
        val rows = state.store.rows(state.accountKey).associateBy { it.wireId }
        for (binding in scope.values.sortedBy { it.workId }) {
            if (state.unreachable || !stillOurs(state)) return
            val chapters = chaptersOf(state, binding.bookId)
            val speaking = chapters.isNotEmpty() && localMarks(state, binding.bookId).any { mark ->
                val row = mark.wireId?.let { rows[it] }
                offerable(state, mark, row, binding, at, chapters) != null
            }
            if (!speaking) {
                val workRow = state.store.work(state.accountKey, binding.workId)
                // Trust is about the downloaded copy that was last compared.
                // Removing a download deletes md_book while md_annotation_work
                // survives; re-downloading the same edition recreates md_book
                // with a newer imported_at. The old reconciled_at then predates
                // the copy on disk, and the account cursor may already be past
                // a tombstone for a mark this device still holds (M3-30/F1).
                // A re-imported book therefore asks its live set again.
                val importedAt = md.books().get(binding.bookId)?.importedAt
                val trusted = workRow != null && workRow.reconciledAt > 0 &&
                    workRow.reconciledAt > at - RECONCILE_INTERVAL_MS &&
                    importedAt != null && importedAt <= workRow.reconciledAt
                if (trusted) {
                    state.agreed += binding.workId
                    continue
                }
            }
            if (binding.workId in state.reconciledThisRound) {
                state.agreed += binding.workId
                continue
            }
            if (state.reconcileBudget <= 0) {
                state.reconcileDeferred = true
                continue
            }
            state.reconcileBudget--
            val asked = askedFor(state, binding.workId)
            val live = fetchLiveSet(state, binding) ?: continue
            if (reconcileWork(state, binding, live.records, live.present, at, asked)) {
                state.agreed += binding.workId
                state.seen += live.present
            }
        }
    }

    // -- 3. Push -----------------------------------------------------------

    private suspend fun ensureWire(state: State, mark: LocalMark): LocalMark {
        if (mark.wireId != null) return mark
        val key = state.wireKey ?: return mark
        return when (mark) {
            is LocalMark.Note -> {
                md.notes().setWireIdIfUnset(mark.note.noteId, MdWireId.forNote(key, mark.note.noteId))
                val fresh = md.notes().get(mark.note.noteId) ?: mark.note
                LocalMark.Note(fresh)
            }

            is LocalMark.Bookmark -> {
                md.bookmarks().setWireIdIfUnset(
                    mark.bookmark.bookmarkId,
                    MdWireId.forBookmark(key, mark.bookmark.bookId, mark.bookmark.chapterId, mark.bookmark.anchor),
                )
                val fresh = md.bookmarks().get(mark.bookmark.bookmarkId) ?: mark.bookmark
                LocalMark.Bookmark(fresh)
            }
        }
    }

    /**
     * The request this mark would make, or null if it would make none. One
     * place, so the phase deciding what to reconcile and the phase deciding
     * what to send cannot drift apart.
     */
    private fun offerable(
        state: State,
        mark: LocalMark,
        row: SyncRow?,
        binding: MdWorkBinding,
        at: Long,
        chapters: List<MdChapter>,
    ): MdAnnotationWire.Item? {
        // Ownership comes before sendability: another account's mark does not
        // take part in this pass at all.
        if (!mark.visibleTo(state.accountKey)) return null
        if (chapters.isEmpty()) return null
        if (row?.pending == true) return null
        if (row != null && row.retryNotBefore > at) return null
        val index = chapterIndex(chapters, mark.chapterId)
        val baseRev = row?.rev ?: 0L
        val edition = binding.editionSha.takeIf { it.isNotBlank() }
        val offer = when (mark) {
            is LocalMark.Note -> MdAnnotationWire.offer(
                mark.note, binding.workId, edition, baseRev, index, chapters.size, state.wireKey,
            )

            is LocalMark.Bookmark -> MdAnnotationWire.offer(
                mark.bookmark, binding.workId, edition, baseRev, index, chapters.size, state.wireKey,
            )
        }
        val item = (offer as? MdAnnotationWire.Offer.Sendable)?.item ?: return null
        if (item.fingerprint == row?.ackedFingerprint) return null
        if (item.fingerprint == row?.rejectedFingerprint) return null
        return item
    }

    private data class PendingOutbound(val row: SyncRow, val claim: LocalMark?)

    private suspend fun push(state: State, scope: Map<String, MdWorkBinding>) {
        val at = state.at
        val rows = state.store.rows(state.accountKey).associateBy { it.wireId }
        val items = mutableListOf<PendingOutbound>()
        for (binding in scope.values.sortedBy { it.workId }) {
            if (binding.workId !in state.agreed) continue
            val chapters = chaptersOf(state, binding.bookId)
            if (chapters.isEmpty()) continue
            for (raw in localMarks(state, binding.bookId)) {
                val mark = ensureWire(state, raw)
                val wireId = mark.wireId ?: continue
                val row = rows[wireId]
                val item = offerable(state, mark, row, binding, at, chapters) ?: continue
                // A mark the server once acknowledged is offered only if this
                // pass saw it in a live set. Anything else is a guess about a
                // tombstone that may have been swept. A mark never confirmed
                // cannot resurrect anything, and a row carrying a tombstone's
                // rev with no acked content is the deliberate revival.
                if (row != null && row.rev >= 1 && row.ackedFingerprint != null && wireId !in state.seen) continue
                val pendingRow = (row ?: SyncRow(
                    accountKey = state.accountKey,
                    wireId = wireId,
                    bookId = binding.bookId,
                    workId = binding.workId,
                )).copy(
                    bookId = binding.bookId,
                    workId = binding.workId,
                    pendingKind = SyncRow.PENDING_WRITE,
                    pendingJson = item.json,
                    pendingRev = item.baseRev,
                    pendingFingerprint = item.fingerprint,
                    updatedAt = at,
                )
                // An unowned row is claimed by this account in the same
                // transaction that stores its pending bytes, never earlier.
                items += PendingOutbound(pendingRow, if (mark.ownerAccount == null) mark else null)
            }
        }
        if (items.isEmpty()) return
        for (batch in items.chunked(MdAnnotationWire.MAX_BATCH)) {
            if (state.unreachable || !stillOurs(state)) return
            val marked = batch.map { it.row }
            val claims = batch.mapNotNull { it.claim }
            var written = false
            accountTx(state) {
                if (!stillOurs(state)) return@accountTx
                state.store.putAll(marked)
                claims.forEach { claim -> claimOwner(state, claim) }
                written = true
            }
            if (!written) return
            if (!postSplitting(state, marked)) return
        }
    }

    // -- 4. Deletes --------------------------------------------------------

    private suspend fun deletes(state: State, scope: Map<String, MdWorkBinding>) {
        val bookIds = scope.values.map { it.bookId }.toSet()
        if (bookIds.isEmpty()) return
        val rows = state.store.rows(state.accountKey)
            .filter { it.bookId in bookIds }
            .sortedWith(compareBy({ it.updatedAt }, { it.wireId }))
        for (row in rows) {
            if (state.unreachable || !stillOurs(state)) return
            if (row.pending) continue
            if (localOf(state, row.wireId) != null) continue
            if (row.rev < 1) {
                // Never acknowledged: rev 0 is not a delete the server takes,
                // and reconciling settles whether it was ever stored.
                accountTx(state) {
                    if (stillOurs(state)) state.store.remove(state.accountKey, row.wireId)
                }
                continue
            }
            // No URL names a dot segment, so this mark cannot be addressed by
            // any client. Marking it pending would be a promise that cannot be
            // kept; left as an ordinary agreement the next live set tells the
            // truth about it.
            if (!LiseurSyncApi.addressable(row.wireId)) {
                Log.i(TAG, "No URL can name ${row.wireId}; leaving it to the server")
                continue
            }
            val marked = row.copy(
                pendingKind = SyncRow.PENDING_DELETE,
                pendingJson = null,
                pendingRev = row.rev,
                pendingFingerprint = null,
                updatedAt = state.at,
            )
            var written = false
            accountTx(state) {
                if (!stillOurs(state)) return@accountTx
                state.store.put(marked)
                written = true
            }
            if (!written) return
            sendDelete(state, marked, row.rev)
        }
    }

    private suspend fun sendDelete(state: State, row: SyncRow, rev: Long) {
        if (!stillOurs(state)) return
        val answer = try {
            http.delete(
                LiseurSyncApi.deleteAnnotation(state.baseUrl, row.wireId, rev),
                state.credentials,
                expected = setOf(LiseurSyncHttp.CONFLICT, LiseurSyncHttp.NOT_FOUND),
            )
        } catch (refused: LiseurSyncRejection) {
            settleRefusedDelete(state, row, refused)
            return
        } catch (e: IOException) {
            Log.i(TAG, "Could not delete Markdown annotation ${row.wireId}", e)
            state.failure = e
            return
        }
        val tombstoneRev = answer.optLong("rev", rev)
        val seq = answer.optLong("seq", row.seq)
        var settled = false
        accountTx(state) {
            if (!stillOurs(state)) return@accountTx
            val stored = state.store.row(state.accountKey, row.wireId) ?: return@accountTx
            val current = stored.takeIf { sameRequest(it, row) } ?: return@accountTx
            settled = true
            if (localOf(state, row.wireId) == null) {
                state.store.remove(state.accountKey, row.wireId)
                return@accountTx
            }
            // Rebuilt while the delete was in the air: keeping the tombstone's
            // rev lets the next push land as a deliberate revival.
            state.store.put(
                current.clearPendingLocal().copy(
                    rev = tombstoneRev,
                    seq = seq,
                    ackedFingerprint = null,
                    updatedAt = now(),
                ),
            )
        }
        if (settled) state.pushed++
    }

    private suspend fun settleRefusedDelete(state: State, row: SyncRow, refused: LiseurSyncRejection) {
        accountTx(state) {
            if (!stillOurs(state)) return@accountTx
            val stored = state.store.row(state.accountKey, row.wireId) ?: return@accountTx
            val current = stored.takeIf { sameRequest(it, row) } ?: return@accountTx
            when (refused.code) {
                LiseurSyncHttp.NOT_FOUND -> state.store.remove(state.accountKey, row.wireId)

                LiseurSyncHttp.CONFLICT -> {
                    val outcome = refused.body?.optJSONObject("server")?.let { MdAnnotationWire.record(it) }
                    val record = (outcome as? MdAnnotationWire.RecordOutcome.Accepted)?.record
                    if (record == null || record.deleted) {
                        state.store.remove(state.accountKey, row.wireId)
                        return@accountTx
                    }
                    val workId = record.workId ?: current.workId
                    val binding = state.bindings[workId] ?: syntheticBinding(state, current, workId)
                    val bookId = binding?.bookId ?: current.bookId
                    val existing = localOf(state, current.wireId)
                    val landed = landedMark(state, record, MdWorkBinding(workId, bookId, binding?.bookUrl ?: "", binding?.editionSha ?: ""), existing)
                    val fp = landed?.let { localFingerprint(it, workId, chaptersOf(state, bookId)) }
                    // Their new words come back unless the reader rebuilt the
                    // mark while the delete was in the air; in that case only
                    // the agreement moves and their newer mark stays to be
                    // offered at the rev this refusal taught.
                    if (existing == null && landed != null) upsertLocal(state, landed)
                    state.store.put(
                        current.clearPendingLocal().copy(
                            bookId = bookId,
                            workId = workId,
                            rev = record.rev,
                            seq = record.seq,
                            ackedFingerprint = fp,
                            updatedAt = now(),
                        ),
                    )
                }

                else -> state.store.put(current.clearPendingLocal().copy(updatedAt = now()))
            }
        }
    }

    // -- Inbound -----------------------------------------------------------

    /**
     * Lays one inbound record over what this device holds, if it should.
     *
     * A record already seen, or one whose local mark has moved on or has a
     * request out, is left alone: the push settles disagreements, and
     * settling them in two places is how two devices take turns overwriting
     * each other. A record for a work bound to no book here is not ours to
     * land. Freshness is judged by seq, never rev.
     */
    private suspend fun land(state: State, record: MdAnnotationWire.Record, onlyWork: String?): Boolean {
        val account = state.accountKey
        val row = state.store.row(account, record.id)
        if (row != null && record.seq <= row.seq) return false
        val local = localOf(state, record.id)
        if (row != null && row.pending) return false
        if (record.deleted) {
            val knownBook = row?.bookId ?: local?.bookId ?: return false
            if (row != null) {
                if (row.workId !in state.bindings) return false
                if (onlyWork != null && row.workId != onlyWork) return false
            } else {
                val owner = state.bindings.values.firstOrNull { it.bookId == knownBook } ?: return false
                if (onlyWork != null && owner.workId != onlyWork) return false
            }
            deleteLocal(state, record.id)
            state.store.remove(account, record.id)
            return true
        }
        val workId = record.workId ?: return false
        if (onlyWork != null && workId != onlyWork) return false
        val binding = state.bindings[workId] ?: return false
        val bookId = binding.bookId
        if (row != null && dirty(state, row, local)) return false
        val chapters = chaptersOf(state, bookId)
        if (row == null && local != null) {
            // Both sides hold this id and nothing here records them ever
            // agreeing: the account was paired again, or a backup was restored
            // over it. Adopt the server's revision, not its words — acked is
            // the server copy's fingerprint, which leaves the local mark
            // reading dirty so the next push offers this reader's version at
            // the rev just learned and the server orders the two.
            val serverCopy = landedMark(state, record, binding, existing = null)
            val fpServer = serverCopy?.let { localFingerprint(it, workId, chapters) }
            val fpLocal = localFingerprint(local, workId, chapters)
            if (serverCopy != null && fpServer != null && fpServer != fpLocal) {
                // The record is this account's; a local row it matches is
                // taken into that account even though its words stay here.
                claimOwner(state, local)
                state.store.put(
                    SyncRow(
                        accountKey = account,
                        wireId = record.id,
                        bookId = bookId,
                        workId = workId,
                        rev = record.rev,
                        seq = record.seq,
                        ackedFingerprint = fpServer,
                        updatedAt = now(),
                    ),
                )
                return true
            }
        }
        val landed = landedMark(state, record, binding, local) ?: return false
        upsertLocal(state, landed)
        val fp = localFingerprint(landed, workId, chapters)
        state.store.put(
            SyncRow(
                accountKey = account,
                wireId = record.id,
                bookId = bookId,
                workId = workId,
                rev = record.rev,
                seq = record.seq,
                ackedFingerprint = fp,
                updatedAt = now(),
            ),
        )
        return true
    }

    /**
     * The local row a live record becomes, keeping the existing row's local
     * keys and the things only this device knows.
     */
    private suspend fun landedMark(
        state: State,
        record: MdAnnotationWire.Record,
        binding: MdWorkBinding,
        existing: LocalMark?,
    ): LocalMark? {
        val bookId = binding.bookId
        val chapters = chaptersOf(state, bookId)
        val path = record.locator?.path ?: return null
        val found = chapters.firstOrNull { it.ident == path }
        val chapter: MdAnnotationWire.ResolvedChapter? = when {
            found != null -> MdAnnotationWire.ResolvedChapter(found.chapterId, found.title)
            existing != null && existing.chapterId.isNotEmpty() && existing.chapterPath == path ->
                MdAnnotationWire.ResolvedChapter(existing.chapterId, chapterTitle(existing))

            else -> null
        }
        return when (record.kind) {
            MdAnnotationWire.KIND_HIGHLIGHT -> {
                val existingNote = (existing as? LocalMark.Note)?.note
                val newId = existingNote?.noteId ?: run {
                    var candidate = record.id
                    if (md.notes().get(candidate) != null) candidate = "w-" + record.id
                    candidate
                }
                val built = MdAnnotationWire.noteFrom(record, bookId, existingNote, chapter, newId) ?: return null
                LocalMark.Note(
                    built.copy(
                        selector = built.selector ?: existingNote?.selector,
                        quoteBefore = built.quoteBefore ?: existingNote?.quoteBefore,
                        quoteAfter = built.quoteAfter ?: existingNote?.quoteAfter,
                        ownerAccount = state.accountKey,
                    ),
                )
            }

            MdAnnotationWire.KIND_BOOKMARK -> {
                val existingBookmark = (existing as? LocalMark.Bookmark)?.bookmark
                val newId = existingBookmark?.bookmarkId ?: run {
                    var candidate = record.id
                    if (md.bookmarks().get(candidate) != null) candidate = "b2-" + record.id
                    candidate
                }
                val built = MdAnnotationWire.bookmarkFrom(record, bookId, existingBookmark, chapter, newId) ?: return null
                LocalMark.Bookmark(
                    built.copy(
                        selector = built.selector ?: existingBookmark?.selector,
                        quoteBefore = built.quoteBefore ?: existingBookmark?.quoteBefore,
                        quoteAfter = built.quoteAfter ?: existingBookmark?.quoteAfter,
                        ownerAccount = state.accountKey,
                    ),
                )
            }

            else -> null
        }
    }

    private fun chapterTitle(mark: LocalMark): String? = when (mark) {
        is LocalMark.Note -> mark.note.chapter
        is LocalMark.Bookmark -> mark.bookmark.chapter
    }

    private companion object {
        const val TAG = "MdAnnotationSync"

        /** The feed's own page cap. */
        const val PAGE = 500

        /** Enough pages to catch up from anything; a guard, not a budget. */
        const val MAX_PAGES = 200

        /** How many works one run may ask a live set for. */
        const val MAX_RECONCILES_PER_RUN = 20

        /** How long a work's live set is taken on trust when nothing is to be pushed. */
        const val RECONCILE_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

        /** How long a refusal that mends itself is left alone. */
        const val DEFER_MS = 24L * 60 * 60 * 1000

        // The server's own words, matched by prefix like the EPUB pass.
        const val REASON_UNKNOWN_WORK = "unknown work"
        const val REASON_UNKNOWN_EDITION = "unknown edition"
        const val REASON_CAP = "annotation cap"
        const val REASON_FUTURE = "client_ts in the future"
    }
}
