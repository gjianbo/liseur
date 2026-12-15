package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.db.BookDao
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.WorkIdentityDao
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdShelfProjection
import com.chmouel.liseur.data.markdown.MdSyncEvent
import com.chmouel.liseur.data.markdown.MdSyncStore
import com.chmouel.liseur.data.markdown.MdSyncStream
import com.chmouel.liseur.data.markdown.isMarkdownBook
import com.chmouel.liseur.data.remote.RemoteCredentials
import org.json.JSONArray
import org.json.JSONObject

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
) {

    /** One page is the server's own maximum; asking for more is ignored. */
    private val pageSize = 500

    /** A server that always says `has_more` must not hold the run for ever. */
    private val maxPages = 8

    /**
     * Runs the pass.
     *
     * Returns whether there is more to read, which the caller uses to schedule
     * the next run sooner. Any failure that is not a `410` is left to the
     * caller's network handling: this pass keeps no failure bookkeeping of its
     * own, because the staging table already is one.
     */
    suspend fun sync(
        baseUrl: String,
        credentials: RemoteCredentials,
        accountKey: String,
        serverDeviceId: String?,
        onlyBookUrl: String? = null,
    ): Boolean {
        val bindings = bindings(accountKey, onlyBookUrl)
        // Nothing on this shelf to sync: the cursor is deliberately untouched,
        // so the first book to arrive seeds from the snapshot instead of
        // re-reading an account's whole history.
        if (bindings.isEmpty()) return false

        val store = MdSyncStore(md)
        val applier = MdPositionApply(md, library, serverDeviceId)
        // Books whose place came *from* the account this pass. Saying it back
        // would be an echo: a new op id on our device carrying the other
        // device's position and its clock, which the server would keep and
        // hand to them as news.
        val arrived = mutableSetOf<String>()
        val receiver = MdPositionReceiver(
            store = store,
            bind = { work -> bindings[work]?.bookId },
            apply = applier::apply,
            now = now,
            afterCommit = { books ->
                arrived += books
                books.forEach { MdShelfProjection.fromStored(md, library, it) }
            },
        )

        if (store.resumeFrom(accountKey, MdSyncStream.POSITIONS) == 0L) {
            // First run for this account: the snapshot is the baseline, and the
            // cursor starts at its sequence rather than at zero.
            if (!seed(accountKey, baseUrl, credentials, receiver, store, bindings)) return false
        }

        val more = pull(accountKey, baseUrl, credentials, receiver, store, bindings)
        // After the pull, not before: a `410` re-reads the snapshot, which
        // covers every work bound right now — so a book that arrived between
        // runs must not also be asked for its own head in the same pass.
        markNewBindings(accountKey, store, bindings)
        retryStaged(accountKey, baseUrl, credentials, receiver, store, bindings, serverDeviceId, arrived)
        push(accountKey, baseUrl, credentials, bindings, skip = arrived)
        return more
    }

    /**
     * The books this account can sync here, by work id.
     *
     * A Markdown book knows its work only because sending it (or downloading it
     * and recording the digest the catalog published) joined the two. A row
     * without one is left out rather than guessed at from its title: the
     * server's own rule is that a bundle is identified by its bytes alone.
     */
    private suspend fun bindings(account: String, onlyBookUrl: String?): Map<String, Binding> {
        val books = if (onlyBookUrl == null) bookDao.allOnce() else listOfNotNull(bookDao.getByUrl(onlyBookUrl))
        // The work's name is the server's, and it lives in `work_alias` —
        // `remoteUuid` is only the catalog's own id for the book, which a
        // Markdown row never has at all. Reading the wrong column made every
        // shelf look unbound, and the pass did nothing.
        val aliases = identityDao.aliasesFor(account).associateBy { it.bookUrl }
        val out = mutableMapOf<String, Binding>()
        for (book in books) {
            if (!book.isMarkdownBook()) continue
            val alias = aliases[book.url] ?: continue
            // A guess is not a name. A low-confidence match is one title and
            // author away from some other book with the same title; the reader
            // has to confirm it before anything is synced under it.
            if (!alias.usable) continue
            // A digest is required, not optional: it is the edition the ops
            // are written against.
            val digest = identityDao.fingerprint(book.url)?.sha256?.takeIf { it.isNotBlank() } ?: continue
            out[alias.workId] = Binding(book.url.removePrefix(MdShelfBridge.URL_PREFIX), digest)
        }
        return out
    }

    /** Builds the baseline from `/v1/heads` and plants the cursor at its sequence. */
    private suspend fun seed(
        account: String,
        baseUrl: String,
        credentials: RemoteCredentials,
        receiver: MdPositionReceiver,
        store: MdSyncStore,
        bindings: Map<String, Binding>,
    ): Boolean {
        val snapshot = try {
            http.get(
                LiseurSyncApi.heads(baseUrl),
                credentials,
                expected = setOf(LiseurSyncHttp.GONE),
            )
        } catch (gone: LiseurSyncRejection) {
            // A brand new client cannot be behind the horizon; if a server says
            // so, there is nothing to do but report and try next run.
            return false
        }
        val seq = MdChangesReader.snapshotSeq(snapshot) ?: return false
        val ops = snapshot.optJSONArray("ops") ?: JSONArray()
        val ordered = JSONArray()
        feed(ops).sortedBy { it.optLong("seq") }.forEach { ordered.put(it) }
        val page = MdChangesReader.page(
            JSONObject()
                .put("ops", ordered)
                .put("high_water", seq)
                .put("has_more", false),
        ) ?: return false
        receiver.receive(account, page)
        // The snapshot said where every bound work stands, so none of them is
        // owed its own head. Revision 0 records "known and seeded, nothing
        // sent yet" without pretending anything was pushed.
        for (binding in bindings.values) {
            store.markPushed(account, binding.bookId, revision = 0, now = now())
        }
        return true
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
            store.markPushed(account, binding.bookId, revision = 0, now = now())
        }
    }

    private suspend fun pull(
        account: String,
        baseUrl: String,
        credentials: RemoteCredentials,
        receiver: MdPositionReceiver,
        store: MdSyncStore,
        bindings: Map<String, Binding>,
    ): Boolean {
        var pages = 0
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
                receiver.resyncRequired(account)
                if (!seed(account, baseUrl, credentials, receiver, store, bindings)) return false
                continue
            }
            val page = MdChangesReader.page(body) ?: return false
            receiver.receive(account, page)
            if (!page.hasMore) return false
        }
        return true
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
        arrived: MutableSet<String>,
    ) {
        receiver.drain(account)
        for (seed in store.seeds(account)) {
            val bookId = bindings[seed.workId]?.bookId ?: continue
            val body = try {
                http.get(
                    LiseurSyncApi.url(baseUrl, "/v1/works/${seed.workId}/positions"),
                    credentials,
                    expected = setOf(LiseurSyncHttp.GONE, LiseurSyncHttp.NOT_FOUND),
                )
            } catch (gone: LiseurSyncRejection) {
                // A work the server no longer holds, or one this token cannot
                // see: the mark is spent, there is nothing to recover.
                store.seedHandled(account, seed.workId)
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
            var moved = false
            for (element in ops) {
                val event = eventOf(account, element) ?: continue
                if (applier.apply(event, bookId)) moved = true else landed = false
            }
            // The shelf is projected from what is stored, and this path writes
            // without going through the receiver's post-commit hook — a seeded
            // book would otherwise keep showing its old fraction until it was
            // opened.
            if (moved) {
                MdShelfProjection.fromStored(md, library, bookId)
                // A place that came from the work's own head is still the
                // account's, not this device's: saying it back would be an echo.
                arrived += bookId
            }
            // A head that could not be placed leaves the mark standing: the
            // payload is gone, and the mark is the only thing that remembers
            // there is something to fetch again.
            if (landed) store.seedHandled(account, seed.workId)
        }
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
        skip: Set<String>,
    ) {
        val store = MdSyncStore(md)
        val key = deviceKey()
        if (key.isBlank()) return
        for ((work, binding) in bindings) {
            // Arrived this pass: the account already knows.
            if (binding.bookId in skip) continue
            val progress = md.progress().get(binding.bookId) ?: continue
            if (store.pushedRevision(account, binding.bookId) == progress.updatedAt) continue
            val op = MdPositionPush.op(
                md, binding.bookId, work, editionSha = binding.sha256, deviceKey = key,
            ) ?: continue
            val body = JSONObject().put("ops", JSONArray().put(SyncOps.toJson(op)))
            try {
                http.post(
                    LiseurSyncApi.url(baseUrl, LiseurSyncApi.OPS),
                    credentials,
                    body,
                )
            } catch (gone: LiseurSyncRejection) {
                // A refusal is about this book's payload, and repeating it every
                // run would never turn into an acceptance. The place stays
                // stored locally; the next checkpoint names a new revision. The
                // other books are still owed their own push.
                continue
            }
            store.markPushed(account, binding.bookId, progress.updatedAt, now())
        }
    }

    /** A book this pass may sync, and the digest the server knows it by. */
    private data class Binding(val bookId: String, val sha256: String)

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
