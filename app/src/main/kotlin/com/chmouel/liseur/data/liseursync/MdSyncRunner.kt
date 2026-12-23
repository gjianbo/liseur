package com.chmouel.liseur.data.liseursync

import androidx.room.withTransaction
import com.chmouel.liseur.data.db.BookDao
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.WorkIdentityDao
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdProgress
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdShelfProjection
import com.chmouel.liseur.data.markdown.MdSyncEvent
import com.chmouel.liseur.data.markdown.MdSyncPushed
import com.chmouel.liseur.data.markdown.MdSyncStore
import com.chmouel.liseur.data.markdown.MdSyncStream
import com.chmouel.liseur.data.remote.AccountWriteGate
import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.RemoteHttpFailure
import com.chmouel.liseur.data.remote.SyncFailure
import com.chmouel.liseur.data.remote.serverAnswered
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/**
 * What one Markdown sync pass reports back to the caller.
 *
 * [more] is whether the account feed has more pages to read, [degraded] is how
 * many staged rows this pass marked `unplaceable`, and [skipped] is how many
 * rows of the account currently carry that reason (the table's stock, not a
 * sum of this pass).
 */
data class MdSyncPass(
    val more: Boolean,
    val degraded: Int = 0,
    val skipped: Int = 0,
    /** Records this pass landed from the Markdown annotation feed. */
    val annotationsPulled: Int = 0,
    /** Writes and deletes the annotation pass saw settled by the server. */
    val annotationsPushed: Int = 0,
    val annotationFailure: IOException? = null,
    val positionFailure: IOException? = null,
)

/**
 * The Markdown half of a sync run.
 *
 * Its own pass rather than a branch of the EPUB one, for three reasons that are
 * all about where the state lives: a Markdown position is in `mdbooks.db` and
 * has to be applied in the same transaction as its cursor, a Markdown book has
 * no file to hash so naming it by fingerprint is not a thing, and most of every
 * account-wide page is somebody else's book.
 *
 * What it does not decide is what a position means — that is [MdPositionApply]
 * — or where it is stored — that is `MdSyncStore`. This class is the order:
 * seed if there is no cursor, read pages, retry what was staged, then say what
 * this device knows.
 */
class MdSyncRunner(
    private val http: LiseurSyncHttp,
    private val md: MdDatabase,
    private val library: LiseurDatabase,
    private val bookDao: BookDao,
    private val identityDao: WorkIdentityDao,
    private val deviceKey: suspend () -> String,
    private val now: () -> Long = System::currentTimeMillis,
    /**
     * The Markdown annotation pass, or null when this runner was built without
     * one. Null keeps every existing behaviour byte for byte; production
     * injects the real pass, which runs after the position pass in the same
     * Markdown stage.
     */
    private val annotations: MdAnnotationSync? = null,
    /**
     * Shared with the account repository. Requests run outside it; each
     * commit re-checks the epoch captured at the start of the pass, so an
     * account switch or a same-account reconnect makes the answer stale.
     */
    private val gate: AccountWriteGate? = null,
) {

    /** One page is the server's own maximum; asking for more is ignored. */
    private val pageSize = 500

    /** A server that always says `has_more` must not hold the run for ever. */
    private val maxPages = 8

    /**
     * Runs the pass.
     *
     * Returns a small report whose [MdSyncPass.more] tells the caller whether
     * there is more to read, which the caller uses to schedule the next run
     * sooner, and whose counts say how many staged positions were skipped.
     * Any failure that is not a `410` is left to the caller's network handling:
     * this pass keeps no failure bookkeeping of its own, because the staging
     * table already is one.
     */
    suspend fun sync(
        baseUrl: String,
        credentials: RemoteCredentials,
        accountKey: String,
        serverDeviceId: String?,
        onlyBookUrl: String? = null,
        epoch: Long = gate?.epoch() ?: 0L,
    ): MdSyncPass {
        val store = MdSyncStore(md)
        val stale = MdSyncPass(more = false, degraded = 0, skipped = 0)
        if (gate != null && gate.epoch() != epoch) return stale
        // Reading and applying are account-wide: the cursor is per account,
        // and advancing it while skipping other bound books would lose their
        // ops for good. `onlyBookUrl` narrows what this pass *uploads*, never
        // what it reads.
        val bindings = bindings(accountKey, null)
        val uploadScope = if (onlyBookUrl == null) bindings else bindings(accountKey, onlyBookUrl)
        // Nothing on this shelf to sync: the cursor is deliberately untouched,
        // so the first book to arrive seeds from the snapshot instead of
        // re-reading an account's whole history. Annotation requests already in
        // flight are still settled first: removing a download keeps its marks
        // and the bytes that were sent for them, and those must finish landing.
        if (bindings.isEmpty()) {
            val settled = annotations?.settleOnly(baseUrl, credentials, accountKey, epoch)
            return pass(store, accountKey, more = false, degraded = 0, annotationReport = settled)
        }

        val applier = MdPositionApply(md, library, serverDeviceId)
        val receiver = MdPositionReceiver(
            store = store,
            bind = { work -> bindings[work]?.bookId },
            apply = applier::apply,
            now = now,
        )

        var degraded = 0
        val firstRun = store.resumeFrom(accountKey, MdSyncStream.POSITIONS) == 0L
        // A cursor that predates the baseline rebuild is not trusted on its
        // own: the old pass could advance past events it never applied. One
        // `/v1/heads` snapshot re-establishes the current place of every work,
        // and only a snapshot that landed is recorded as rebuilt.
        val rebuildOwed = !firstRun && !store.baselineRebuilt(accountKey)
        if (firstRun || rebuildOwed) {
            // First run for this account: the snapshot is the baseline, and the
            // cursor starts at its sequence rather than at zero.
            val seeded = seed(accountKey, baseUrl, credentials, receiver, store, bindings, epoch)
                ?: run {
                    val annotated = annotations?.sync(baseUrl, credentials, accountKey, onlyBookUrl, epoch)
                    return pass(store, accountKey, more = false, degraded = degraded, annotationReport = annotated)
                }
            degraded += seeded.degraded
        }

        val pulled = pull(accountKey, baseUrl, credentials, receiver, store, bindings, epoch)
        degraded += pulled.degraded
        // After the pull, not before: a `410` re-reads the snapshot, which
        // covers every work bound right now — so a book that arrived between
        // runs must not also be asked for its own head in the same pass.
        commit(epoch) { markNewBindings(accountKey, store, bindings) } ?: return stale
        val retried = retryStaged(
            accountKey,
            baseUrl,
            credentials,
            receiver,
            store,
            bindings,
            serverDeviceId,
            epoch,
        )
        degraded += retried.degraded
        // The cursor may already have committed when a previous run stopped
        // before reaching the shelf. Repair from the durable remote position
        // even when this run has no fresh events.
        commit(epoch) {
            for (binding in bindings.values) {
                MdShelfProjection.fromStored(md, library, binding.bookId, remoteOnly = true)
            }
        } ?: return stale
        val pushed = push(accountKey, baseUrl, credentials, uploadScope - retried.staleWorks, epoch = epoch)
        // Markdown annotations ride the same stage, after the positions, so a
        // work bound by this pass is already usable to them.
        val annotated = annotations?.sync(baseUrl, credentials, accountKey, onlyBookUrl, epoch)
        return pass(
            store,
            accountKey,
            more = pulled.more || pushed.more || retried.staleWorks.isNotEmpty() || annotated?.hasMore == true,
            degraded = degraded,
            annotationReport = annotated,
            positionFailure = retried.failure ?: pushed.failure,
        )
    }

    /** Records the server sequence of a locally accepted Markdown status act. */
    suspend fun recordLocalStatusAccepted(
        accountKey: String,
        bookUrl: String,
        workId: String,
        seq: Long,
        epoch: Long = gate?.epoch() ?: 0L,
    ) {
        if (seq <= 0L || workId.isBlank() || !MdShelfBridge.isMarkdownUrl(bookUrl)) return
        val bookId = bookUrl.removePrefix(MdShelfBridge.URL_PREFIX)
        commit(epoch) { MdSyncStore(md).recordLocalStatusAccepted(accountKey, workId, bookId, seq) }
    }

    /** Reads the account's unplaceable stock back from the table. */
    private suspend fun pass(
        store: MdSyncStore,
        accountKey: String,
        more: Boolean,
        degraded: Int,
        annotationReport: MdAnnotationReport? = null,
        positionFailure: IOException? = null,
    ): MdSyncPass = MdSyncPass(
        more = more,
        degraded = degraded,
        skipped = store.eventCount(accountKey, MdSyncEvent.REASON_UNPLACEABLE),
        annotationsPulled = annotationReport?.pulled ?: 0,
        annotationsPushed = annotationReport?.pushed ?: 0,
        annotationFailure = annotationReport?.failure,
        positionFailure = positionFailure,
    )

    /**
     * The books this account can sync here, by work id.
     *
     * A Markdown book knows its work only because sending it (or downloading it
     * and recording the digest the catalog published) joined the two. A row
     * without one is left out rather than guessed at from its title: the
     * server's own rule is that a bundle is identified by its bytes alone.
     */
    private suspend fun bindings(account: String, onlyBookUrl: String?): Map<String, Binding> {
        // The rule lives in one place so the position pass and the annotation
        // pass always agree on which Markdown books are bound here.
        return mdWorkBindings(bookDao, identityDao, account, onlyBookUrl)
            .mapValues { (_, binding) -> Binding(binding.bookId, binding.editionSha) }
    }

    /** Builds the baseline from `/v1/heads` and plants the cursor at its sequence. */
    private suspend fun seed(
        account: String,
        baseUrl: String,
        credentials: RemoteCredentials,
        receiver: MdPositionReceiver,
        store: MdSyncStore,
        bindings: Map<String, Binding>,
        epoch: Long,
    ): MdReceiveReport? {
        val snapshot = http.get(LiseurSyncApi.heads(baseUrl), credentials)
        val seq = MdChangesReader.snapshotSeq(snapshot) ?: throw RemoteHttpFailure(SyncFailure.Malformed)
        val ops = snapshot.optJSONArray("ops") ?: throw RemoteHttpFailure(SyncFailure.Malformed)
        val ordered = JSONArray()
        feed(ops).sortedBy { it.optLong("seq") }.forEach { ordered.put(it) }
        val page = MdChangesReader.page(
            JSONObject()
                .put("ops", ordered)
                .put("high_water", seq)
                .put("has_more", false),
        ) ?: return null
        return commit(epoch) {
            md.withTransaction {
                if (seq < store.resumeFrom(account, MdSyncStream.POSITIONS)) {
                    store.resetReceivedPositions(account)
                    val urls = bindings.values.map { MdShelfBridge.urlFor(it.bookId) }.distinct()
                    if (urls.isNotEmpty()) {
                        library.withTransaction {
                            urls.chunked(900).forEach { chunk ->
                                library.syncPeerStateDao().resetStatusAcknowledgements(account, chunk)
                            }
                        }
                    }
                }
                // An authoritative baseline may be lower after a server restore.
                // Ordinary pages still use the monotonic cursor update.
                store.establish(account, MdSyncStream.POSITIONS, seq, now())
                val report = receiver.receive(account, page)
            // The snapshot said where every bound work stands, so none of them
            // is owed its own head. Seeded records "known, nothing sent yet"
            // without pretending anything was pushed — and without overwriting
            // a real confirmation the account already holds.
                for (binding in bindings.values) {
                    store.seedIfUnwritten(account, binding.bookId, now = now())
                }
                store.markBaseline(account, now())
                report
            }
        }
    }

    /**
     * Gives a book that arrived after the snapshot its own head.
     *
     * The feed only carries what happened after the cursor, so a book bound
     * later has its whole history behind it. Its own `/v1/works/{id}/positions`
     * is the one read that says where the reader was.
     */
    private suspend fun markNewBindings(
        account: String,
        store: MdSyncStore,
        bindings: Map<String, Binding>,
    ) {
        for ((work, binding) in bindings) {
            if (store.pushedRevision(account, binding.bookId) != null) continue
            store.needsSeed(account, work, MdSyncStore.SEED_NEW_BINDING, now())
            store.seedIfUnwritten(account, binding.bookId, now = now())
        }
    }

    private suspend fun pull(
        account: String,
        baseUrl: String,
        credentials: RemoteCredentials,
        receiver: MdPositionReceiver,
        store: MdSyncStore,
        bindings: Map<String, Binding>,
        epoch: Long,
    ): PullResult {
        var pages = 0
        var degraded = 0
        while (pages++ < maxPages) {
            val since = store.resumeFrom(account, MdSyncStream.POSITIONS)
            val body = try {
                http.get(
                    LiseurSyncApi.changes(baseUrl, since = since, limit = pageSize),
                    credentials,
                    expected = setOf(LiseurSyncHttp.GONE),
                )
            } catch (gone: LiseurSyncRejection) {
                // Park the cursor and rebuild from the snapshot, rather than
                // replaying a history the server has already compacted away.
                // Then carry on in this same pass from the new starting point,
                // so a resynced account does not have to wait a whole run.
                val seeded = seed(account, baseUrl, credentials, receiver, store, bindings, epoch)
                    ?: return PullResult(more = false, degraded = degraded)
                degraded += seeded.degraded
                continue
            }
            val page = MdChangesReader.page(body) ?: throw RemoteHttpFailure(SyncFailure.Malformed)
            if (!page.hasMore && page.highWater < since) {
                // The server moved to an older sequence space (a restore or a
                // replacement instance): rebuild from its snapshot instead of
                // keeping a cursor no future page can reach past.
                val seeded = seed(account, baseUrl, credentials, receiver, store, bindings, epoch)
                    ?: return PullResult(more = false, degraded = degraded)
                degraded += seeded.degraded
                continue
            }
            if (page.hasMore && page.advanceTo?.let { it > since } != true) {
                throw RemoteHttpFailure(SyncFailure.Malformed)
            }
            val applied = commit(epoch) { receiver.receive(account, page) }
                ?: return PullResult(more = false, degraded = degraded)
            degraded += applied.degraded
            // A `has_more` page with no advanceable seq is a stall: stopping
            // and leaving the cursor in place is the only safe answer, and it
            // is not "more" work the coordinator may immediately retry.
            if (!page.continues) return PullResult(more = false, degraded = degraded)
        }
        return PullResult(more = true, degraded = degraded)
    }

    /**
     * Applies what was waiting for a book, and seeds the works that have a mark.
     *
     * A work gets a seed mark when its payloads were dropped, when its download
     * was removed, and when a book is bound for the first time after the
     * account's cursor was already established. The only way back from any of
     * those is the work's own head.
     */
    private suspend fun retryStaged(
        account: String,
        baseUrl: String,
        credentials: RemoteCredentials,
        receiver: MdPositionReceiver,
        store: MdSyncStore,
        bindings: Map<String, Binding>,
        serverDeviceId: String?,
        epoch: Long,
    ): SeedRetry {
        val staleWorks = mutableSetOf<String>()
        var failure: IOException? = null
        val degraded = (commit(epoch) { receiver.drain(account) }
            ?: return SeedRetry(0, staleWorks)).degraded
        for (seed in store.seeds(account)) {
            if (gate != null && gate.epoch() != epoch) break
            val bookId = bindings[seed.workId]?.bookId ?: continue
            val body = try {
                http.get(
                    LiseurSyncApi.url(baseUrl, "/v1/works/${seed.workId}/positions"),
                    credentials,
                    expected = setOf(LiseurSyncHttp.NOT_FOUND),
                )
            } catch (gone: LiseurSyncRejection) {
                if (gone.error == "work not found") {
                    forgetStaleBinding(account, seed.workId, bookId, epoch)
                    staleWorks += seed.workId
                } else {
                    failure = failure ?: gone
                }
                continue
            } catch (e: IOException) {
                if (!e.serverAnswered()) throw e
                failure = failure ?: e
                continue
            }
            val applier = MdPositionApply(md, library, serverDeviceId)
            // Both shapes, because the wire has both: `status` is an array of
            // status acts (one per device that has said something), and `ops`
            // arrives newest first. Reading it with `optJSONObject` would have
            // dropped every status act silently — found by running this against
            // a real server.
            val statuses = when (val raw = body.opt("status")) {
                is JSONArray -> feed(raw)
                is JSONObject -> listOf(raw)
                else -> emptyList()
            }
            val ops = (statuses + feed(body.optJSONArray("ops"))).sortedBy { it.optLong("seq") }
            var landed = true
            commit(epoch) { md.withTransaction {
                for (element in ops) {
                    val event = eventOf(account, element) ?: continue
                    when (val outcome = applier.apply(event, bookId)) {
                        MdApplyOutcome.Done -> Unit
                        is MdApplyOutcome.Unplaceable -> logMdPositionDowngrade(event, outcome.reason)
                        MdApplyOutcome.Retry -> landed = false
                        MdApplyOutcome.DeferredStatus -> store.inTransaction { dao -> store.insert(dao, event) }
                    }
                }
                // A head that could not be placed leaves the mark standing: the
                // payload is gone, and the mark is the only thing that remembers
                // there is something to fetch again.
                if (landed) {
                    val conflict = store.pushed(account, bookId)
                    if (conflict?.state == MdSyncPushed.STATE_CONFLICT) {
                        val retryId = SyncOps.opIdFor("md-retry:${conflict.opId}", seed.workId, conflict.revision)
                        store.retryConflict(account, bookId, retryId, now())
                    }
                    store.seedHandled(account, seed.workId)
                }
            } } ?: break
        }
        return SeedRetry(degraded, staleWorks, failure)
    }

    /**
     * Says what this device knows, for every book whose place moved here.
     *
     * Only what has not been sent: a push is idempotent, so re-sending is not a
     * correctness problem, but a shelf of books would spend a request each on
     * every run to be told `duplicate`.
     */
    private suspend fun push(
        account: String,
        baseUrl: String,
        credentials: RemoteCredentials,
        bindings: Map<String, Binding>,
        epoch: Long,
    ): WorkPush {
        val store = MdSyncStore(md)
        val key = deviceKey()
        if (key.isBlank()) return WorkPush()
        var more = false
        var failure: IOException? = null
        for ((work, binding) in bindings) {
            if (gate != null && gate.epoch() != epoch) return WorkPush()
            val progress = md.progress().get(binding.bookId) ?: continue
            // A place that came from the account (or a status act's echo) is
            // not this device's to say back.
            if (progress.origin == MdProgress.ORIGIN_REMOTE) continue
            val settled = store.pushed(account, binding.bookId)
            val matching = settled?.takeIf { it.revision == progress.updatedAt }
            if (matching?.state == MdSyncPushed.STATE_CONFIRMED || matching?.state == MdSyncPushed.STATE_CONFLICT) continue
            val snapshot = (if (progress.chapterFraction == null) {
                commit(epoch) { MdShelfProjection.freezeLegacyFraction(md, library, progress) }
            } else progress) ?: continue
            val currentOp = MdPositionPush.op(
                md, binding.bookId, work, editionSha = binding.sha256, deviceKey = key,
                snapshot = snapshot,
            ) ?: continue
            val op = if (matching?.state == MdSyncPushed.STATE_RETRY) currentOp.copy(opId = matching.opId) else currentOp
            val body = JSONObject().put("ops", JSONArray().put(SyncOps.toJson(op)))
            val answer = try {
                http.post(
                    LiseurSyncApi.url(baseUrl, LiseurSyncApi.OPS),
                    credentials,
                    body,
                    expected = setOf(LiseurSyncHttp.BAD_REQUEST),
                )
            } catch (refused: LiseurSyncRejection) {
                if (refused.isStaleIdentity && (refused.workId == null || refused.workId == work) &&
                    (refused.opId == null || refused.opId == op.opId)
                ) {
                    if (forgetStaleBinding(account, work, binding.bookId, epoch)) more = true
                } else {
                    failure = failure ?: refused
                }
                continue
            } catch (e: IOException) {
                if (!e.serverAnswered()) throw e
                failure = failure ?: e
                continue
            }
            // Only the server's per-op answer for this exact op settles the
            // snapshot it was built from. A lost response leaves it owed; the
            // retry sends the same bytes, so the server calls it a duplicate.
            when (opStatus(answer, op.opId)) {
                "applied", "duplicate" -> commit(epoch) {
                    store.confirmPushed(account, binding.bookId, progress.updatedAt, op.opId, now())
                }
                "conflict" -> {
                    val saved = commit(epoch) { md.withTransaction {
                        store.markConflict(account, binding.bookId, progress.updatedAt, op.opId, now())
                        store.needsSeed(account, work, MdSyncStore.SEED_CONFLICT, now())
                    } }
                    if (saved != null) more = true
                }
                else -> failure = failure ?: RemoteHttpFailure(SyncFailure.Malformed)
            }
        }
        return WorkPush(more, failure)
    }

    private suspend fun forgetStaleBinding(account: String, work: String, bookId: String, epoch: Long): Boolean =
        commit(epoch) {
            val url = MdShelfBridge.urlFor(bookId)
            if (identityDao.alias(url, account)?.workId != work) return@commit false
            md.withTransaction {
                md.sync().dropPushedBook(account, bookId)
                MdSyncStore(md).seedHandled(account, work)
            }
            identityDao.deleteAliasIfStale(url, account, work)
            true
        } == true

    /** Runs a write only while the pass's epoch still stands; null means stale. */
    private suspend fun <T> commit(epoch: Long, block: suspend () -> T): T? =
        if (gate == null) block() else gate.writing(epoch, block)

    /** The server's verdict for [opId], or null when it did not name that op. */
    private fun opStatus(answer: JSONObject, opId: String): String? {
        val results = answer.optJSONArray("results") ?: return null
        for (index in 0 until results.length()) {
            val item = results.optJSONObject(index) ?: continue
            if (item.optString("op_id") == opId) return item.optString("status").takeIf { it.isNotEmpty() }
        }
        return null
    }

    /** A book this pass may sync, and the digest the server knows it by. */
    private data class Binding(val bookId: String, val sha256: String)

    /** What [pull] read, and how many staged rows its pages downgraded. */
    private data class PullResult(val more: Boolean, val degraded: Int)

    private data class SeedRetry(val degraded: Int, val staleWorks: Set<String>, val failure: IOException? = null)
    private data class WorkPush(val more: Boolean = false, val failure: IOException? = null)

    /** One record of a feed array, as a staged-shaped event. */
    private fun eventOf(account: String, json: JSONObject): MdSyncEvent? {
        val op = MdChangesReader.op(json) ?: return null
        return MdSyncEvent(
            accountKey = account,
            stream = MdSyncStream.POSITIONS.wire,
            seq = op.seq,
            workId = op.workId,
            opId = op.opId,
            kind = op.kind,
            payload = op.payload,
            reason = MdSyncEvent.REASON_PENDING,
            receivedAt = now(),
        )
    }

    private fun feed(array: JSONArray?): List<JSONObject> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }
}
