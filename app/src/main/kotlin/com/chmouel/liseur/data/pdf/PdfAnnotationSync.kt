package com.chmouel.liseur.data.pdf

import android.util.Log
import com.chmouel.liseur.data.db.BookDao
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.WorkIdentityDao
import com.chmouel.liseur.data.liseursync.LiseurSyncApi
import com.chmouel.liseur.data.liseursync.LiseurSyncHttp
import com.chmouel.liseur.data.liseursync.LiseurSyncRejection
import com.chmouel.liseur.data.remote.AccountWriteGate
import com.chmouel.liseur.data.remote.RemoteCredentials
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal data class PdfWorkBinding(
    val workId: String,
    val bookId: String,
    val bookUrl: String,
    val editionSha: String,
)

internal suspend fun pdfWorkBindings(
    bookDao: BookDao,
    identityDao: WorkIdentityDao,
    account: String,
    onlyBookUrl: String?,
): Map<String, PdfWorkBinding> {
    val books = if (onlyBookUrl == null) bookDao.allOnce() else listOfNotNull(bookDao.getByUrl(onlyBookUrl))
    val aliases = identityDao.aliasesFor(account).associateBy { it.bookUrl }
    val out = linkedMapOf<String, PdfWorkBinding>()
    for (book in books) {
        if (!book.isPdfBook()) continue
        val alias = aliases[book.url] ?: continue
        if (!alias.usable) continue
        val digest = PdfShelfBridge.bookIdOf(book.url) ?: identityDao.fingerprint(book.url)?.sha256
        val digestNorm = digest?.takeIf { it.isNotBlank() } ?: continue
        val edition = alias.editionSha?.takeIf { it.isNotBlank() }
        if (edition != null && !edition.equals(digestNorm, ignoreCase = true)) continue
        out[alias.workId] = PdfWorkBinding(alias.workId, digestNorm, book.url, digestNorm)
    }
    return out
}

/**
 * The protocol identity of a PDF annotation.
 *
 * The wire id has to fit the server's 64-byte id and has to differ between
 * two devices that independently mark the same page: a local row id does
 * neither. Mixing the device key into the hash keeps the two apart and makes
 * the id stable for the row's whole life, so a retry replays the same record
 * instead of creating another one. 37 ASCII bytes.
 */
internal object PdfWireId {
    const val PREFIX = "pdf1-"
    private const val NAMESPACE = "liseur-pdf-annotation-v1"

    fun forLocal(deviceKey: String, bookId: String, kind: String, rowId: Long): String {
        val material = "$NAMESPACE\u0000$deviceKey\u0000$bookId\u0000$kind\u0000$rowId"
        val hex = MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return PREFIX + hex.take(32)
    }
}

/**
 * The palette tokens liseur-sync knows, and the ARGB values the PDF reader
 * stores (the same colours as `HighlightTint`, so a colour that arrives from
 * another device paints exactly like one chosen here).
 */
internal object PdfAnnotationColors {
    const val YELLOW = 0xFFFFD54F.toInt()
    const val GREEN = 0xFF9CCC65.toInt()
    const val BLUE = 0xFF64B5F6.toInt()
    const val PINK = 0xFFF06292.toInt()
    const val PURPLE = 0xFFB39DDB.toInt()
    const val ORANGE = 0xFFFFB74D.toInt()

    fun token(argb: Int): String = when (argb) {
        GREEN -> "green"
        BLUE -> "blue"
        PINK -> "pink"
        PURPLE -> "purple"
        ORANGE -> "orange"
        else -> "yellow"
    }

    fun argb(token: String?): Int = when (token?.lowercase()) {
        "green" -> GREEN
        "blue" -> BLUE
        "pink" -> PINK
        "purple" -> PURPLE
        "orange" -> ORANGE
        else -> YELLOW
    }
}

data class PdfAnnotationReport(
    val pulled: Int = 0,
    val pushed: Int = 0,
    val hasMore: Boolean = false,
    val pending: Boolean = false,
    val failure: IOException? = null,
)

/**
 * Keeps native PDF highlights and bookmarks in step with liseur-sync's
 * annotation API (ADR-0028).
 *
 * Positions already travel through `reading_progress` and the opaque locator;
 * this pass is the marks. Order per run: replay anything a previous run left
 * in flight, read the feed, then offer this device's changes and deletions.
 * A push's exact request bytes are stored before the call and replayed from
 * storage until the server answers, so a lost answer cannot turn one mark
 * into two records or a retry into a different request.
 *
 * Local rows carry their wire id once minted, and a record pulled from another
 * device keeps the id it arrived under. That is the whole mapping: no local
 * primary key ever crosses the wire, so two devices' row ids cannot collide.
 */
class PdfAnnotationSync(
    private val pdf: PdfBooksDatabase,
    private val library: LiseurDatabase,
    private val bookDao: BookDao,
    private val identityDao: WorkIdentityDao,
    private val deviceKey: suspend () -> String = { "local" },
    private val http: LiseurSyncHttp = LiseurSyncHttp(),
    private val now: () -> Long = System::currentTimeMillis,
    /** The account switch gate: a pass started before a switch cannot write after it. */
    private val gate: AccountWriteGate? = null,
) {
    private val dao get() = pdf.pdfDao()
    private var activeEpoch = 0L

    private fun stillOurs(): Boolean {
        val g = gate ?: return true
        return g.epoch() == activeEpoch
    }

    suspend fun sync(
        baseUrl: String,
        credentials: RemoteCredentials,
        peerId: String,
        bookUrl: String? = null,
    ): PdfAnnotationReport {
        val bindings = pdfWorkBindings(bookDao, identityDao, peerId, bookUrl)
        if (bindings.isEmpty()) return PdfAnnotationReport()
        activeEpoch = gate?.epoch() ?: 0L
        val tx = Session(baseUrl, credentials, peerId)
        var pulled = 0
        var pushed = 0
        var pending = false
        var hasMore = false

        // 0. Settle what a previous run wrote down but never heard back on.
        try {
            pushed += settle(tx)
        } catch (e: IOException) {
            Log.w(TAG, "PDF annotation settle failed", e)
            return PdfAnnotationReport(failure = e, pushed = pushed)
        }

        // 1. Pull what changed elsewhere.
        try {
            val r = pull(tx, bindings)
            pulled = r.first
            hasMore = r.second
        } catch (e: IOException) {
            Log.w(TAG, "PDF annotation pull failed", e)
            return PdfAnnotationReport(pulled = pulled, pushed = pushed, hasMore = hasMore, failure = e)
        }

        // 2. Push local changes, then deletions.
        for (binding in bindings.values) {
            if (bookUrl != null && binding.bookUrl != bookUrl) continue
            try {
                val r = pushBook(tx, binding)
                pushed += r.first
                pending = pending || r.second
            } catch (e: IOException) {
                Log.w(TAG, "PDF annotation push failed for ${binding.bookId}", e)
                return PdfAnnotationReport(pulled = pulled, pushed = pushed, pending = true, hasMore = hasMore, failure = e)
            }
        }
        return PdfAnnotationReport(pulled = pulled, pushed = pushed, hasMore = hasMore, pending = pending, failure = null)
    }

    private inner class Session(
        val baseUrl: String,
        val credentials: RemoteCredentials,
        val peerId: String,
    ) {
        val annotationsUrl = LiseurSyncApi.url(baseUrl, LiseurSyncApi.ANNOTATIONS)
    }

    // -- 0. Settle ---------------------------------------------------------

    private suspend fun settle(tx: Session): Int {
        var settled = 0
        val waiting = dao.syncStatesForPeer(tx.peerId).filter { it.pendingJson != null }
        for (state in waiting) {
            if (!stillOurs()) return settled
            if (sendPending(tx, state) == 1) settled++
        }
        return settled
    }

    /**
     * Sends one stored request body verbatim and settles its state from the
     * answer. 1 means the server now holds the record (or a conflict replaced
     * it), 0 means the answer was a refusal that will not improve by asking
     * again. IOExceptions propagate so the run reports a failure.
     */
    private suspend fun sendPending(tx: Session, state: PdfAnnotationSyncState): Int {
        val body = state.pendingJson ?: return 0
        val answer = try {
            http.postRaw(
                tx.annotationsUrl,
                tx.credentials,
                body,
                expected = setOf(LiseurSyncHttp.BAD_REQUEST, LiseurSyncHttp.TOO_LARGE),
            )
        } catch (e: LiseurSyncRejection) {
            // The batch itself was refused (malformed body, too large). Nothing
            // about retrying the identical bytes can help; keep the mark and let
            // a later edit build a fresh request.
            Log.w(TAG, "PDF annotation batch refused: ${e.code} ${e.error ?: e.rawBody.take(120)}")
            dao.upsertSyncState(state.copy(pendingJson = null, ackedAt = sentAt(body) ?: state.ackedAt))
            return 0
        }
        val item = answer.optJSONArray("results")?.optJSONObject(0)
            ?: return 0
        return when (item.optString("status")) {
            "applied", "duplicate" -> {
                dao.upsertSyncState(
                    state.copy(
                        rev = item.optLong("rev", state.rev),
                        seq = item.optLong("seq", state.seq),
                        ackedAt = sentAt(body) ?: state.ackedAt,
                        deleted = false,
                        pendingJson = null,
                    ),
                )
                1
            }
            "conflict" -> {
                // Another device wrote this record after the version we sent
                // against. The server orders; its copy wins on this device.
                val server = item.optJSONObject("server")
                if (server != null) {
                    applyRecord(tx.peerId, state.bookId, state.workId, server, force = true)
                } else {
                    dao.upsertSyncState(state.copy(pendingJson = null))
                }
                1
            }
            "invalid" -> {
                Log.w(TAG, "PDF annotation rejected: ${item.optString("reason")}")
                dao.upsertSyncState(state.copy(pendingJson = null, ackedAt = sentAt(body) ?: state.ackedAt))
                0
            }
            else -> {
                Log.w(TAG, "PDF annotation answer not understood: ${item.optString("status")}")
                dao.upsertSyncState(state.copy(pendingJson = null, ackedAt = sentAt(body) ?: state.ackedAt))
                0
            }
        }
    }

    private fun sentAt(body: String): Long? = runCatching {
        JSONObject(body).optJSONArray("annotations")?.optJSONObject(0)?.optString("client_ts")
    }.getOrNull()?.let(::parseWireTime)

    // -- 1. Pull -----------------------------------------------------------

    private suspend fun pull(tx: Session, bindings: Map<String, PdfWorkBinding>): Pair<Int, Boolean> {
        var cursor = dao.cursor(tx.peerId)?.seq ?: 0L
        var pulled = 0
        var guard = 20
        while (guard-- > 0) {
            if (!stillOurs()) return pulled to false
            val page = http.readForWorks(
                LiseurSyncApi.annotationChanges(tx.baseUrl, since = cursor, limit = 200),
                tx.credentials,
                bindings.keys,
                stillCurrent = { true },
            ) ?: return pulled to false
            val array = page.optJSONArray("annotations") ?: JSONArray()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val binding = bindings[item.optString("work_id")] ?: continue
                if (applyRecord(tx.peerId, binding.bookId, binding.workId, item)) pulled++
            }
            val next = if (page.has("next_since")) {
                page.optLong("next_since", cursor)
            } else {
                page.optLong("high_water", cursor)
            }.coerceAtLeast(cursor)
            dao.upsertCursor(PdfAnnotationCursor(tx.peerId, next))
            cursor = next
            if (!page.optBoolean("has_more", false)) return pulled to false
        }
        return pulled to true
    }

    /**
     * Files one server record: a tombstone removes the local row, a live record
     * replaces it. A local change newer than what the server had acknowledged
     * is not overwritten — the push step will send it at the rev just learned.
     */
    private suspend fun applyRecord(
        peerId: String,
        bookId: String,
        workId: String,
        item: JSONObject,
        force: Boolean = false,
    ): Boolean {
        if (!stillOurs()) return false
        val id = item.optString("id").takeIf { it.isNotBlank() } ?: return false
        val seq = item.optLong("seq", 0)
        val rev = item.optLong("rev", 0)
        val existing = dao.syncState(peerId, id)
        if (!force && existing != null && seq <= existing.seq) return false
        if (!force && existing?.pendingJson != null) return false
        val deleted = item.optBoolean("deleted", false)
        if (deleted) {
            deleteLocal(id)
            dao.upsertSyncState(
                PdfAnnotationSyncState(
                    peerId, id, bookId, workId,
                    existing?.kind ?: item.optString("kind"),
                    rev, seq, now(), deleted = true, pendingJson = null,
                ),
            )
            return true
        }
        val kind = item.optString("kind")
        val locator = item.optJSONObject("locator") ?: return false
        if (locator.optString("format") != "liseur-pdf") return false
        val serverAt = parseWireTime(item.optString("updated_at"))
            ?: parseWireTime(item.optString("client_ts"))
            ?: now()
        when (kind) {
            "bookmark" -> {
                val local = dao.bookmarkByWireId(id)
                val dirty = !force && local != null && (existing == null || local.createdAt > existing.ackedAt)
                if (!dirty) {
                    val entity = PdfBookmarkEntity(
                        id = local?.id ?: 0,
                        bookId = bookId,
                        page = locator.optInt("page", 0),
                        offsetFraction = locator.optDouble("offset", 0.0),
                        title = item.optString("excerpt", ""),
                        createdAt = parseWireTime(item.optString("client_ts")) ?: serverAt,
                        wireId = id,
                    )
                    if (local != null) dao.updateBookmark(entity) else dao.insertBookmark(entity)
                }
                dao.upsertSyncState(
                    PdfAnnotationSyncState(peerId, id, bookId, workId, kind, rev, seq, serverAt, deleted = false, pendingJson = null),
                )
            }
            "highlight", "note" -> {
                val local = dao.annotationByWireId(id)
                val dirty = !force && local != null && (existing == null || local.updatedAt > existing.ackedAt)
                if (!dirty) {
                    val body = item.optString("body", "")
                    val rects = locator.optJSONArray("rects")?.let { PdfRectsCodec.decode(it.toString()) } ?: emptyList()
                    val entity = PdfAnnotationEntity(
                        id = local?.id ?: 0,
                        bookId = bookId,
                        page = locator.optInt("page", 0),
                        kind = if (body.isNotBlank()) "NOTE" else "HIGHLIGHT",
                        rectsJson = PdfRectsCodec.encode(rects),
                        selectedText = item.optString("excerpt", ""),
                        note = body,
                        color = PdfAnnotationColors.argb(item.optString("color")),
                        createdAt = local?.createdAt ?: (parseWireTime(item.optString("client_ts")) ?: serverAt),
                        updatedAt = serverAt,
                        wireId = id,
                    )
                    if (local != null) dao.updateAnnotation(entity) else dao.insertAnnotation(entity)
                }
                dao.upsertSyncState(
                    PdfAnnotationSyncState(peerId, id, bookId, workId, kind, rev, seq, serverAt, deleted = false, pendingJson = null),
                )
            }
            else -> return false
        }
        return true
    }

    private suspend fun deleteLocal(wireId: String) {
        dao.annotationByWireId(wireId)?.let { dao.deleteAnnotation(it.id) }
        dao.bookmarkByWireId(wireId)?.let { dao.deleteBookmark(it.id) }
    }

    // -- 2. Push -----------------------------------------------------------

    /** Returns pushed count and whether something is still owed. */
    private suspend fun pushBook(tx: Session, binding: PdfWorkBinding): Pair<Int, Boolean> {
        var pushed = 0
        var pending = false
        val key = deviceKey()
        val states = dao.syncStatesForBook(tx.peerId, binding.bookId).associateBy { it.localId }
        val present = mutableSetOf<String>()
        if (!stillOurs()) return pushed to true

        for (note in dao.allAnnotations(binding.bookId)) {
            val wireId = note.wireId?.takeIf { it.isNotBlank() }
                ?: PdfWireId.forLocal(key, binding.bookId, "a", note.id).also {
                    dao.setAnnotationWireId(note.id, it)
                }
            present += wireId
            val state = states[wireId]
            if (state?.pendingJson != null) {
                pending = true
                continue
            }
            val acked = state?.ackedAt ?: 0L
            val needsPush = state == null || state.deleted || acked < note.updatedAt
            if (!needsPush) continue
            val payload = annotationPayload(binding, wireId, note, baseRev = state?.rev ?: 0)
            val waiting = stage(tx, state, binding, wireId, "highlight", payload)
            if (sendPending(tx, waiting) == 1) pushed++ else pending = true
        }

        for (bm in dao.allBookmarks(binding.bookId)) {
            val wireId = bm.wireId?.takeIf { it.isNotBlank() }
                ?: PdfWireId.forLocal(key, binding.bookId, "b", bm.id).also {
                    dao.setBookmarkWireId(bm.id, it)
                }
            present += wireId
            val state = states[wireId]
            if (state?.pendingJson != null) {
                pending = true
                continue
            }
            val acked = state?.ackedAt ?: 0L
            val needsPush = state == null || state.deleted || acked < bm.createdAt
            if (!needsPush) continue
            val payload = bookmarkPayload(binding, wireId, bm, baseRev = state?.rev ?: 0)
            val waiting = stage(tx, state, binding, wireId, "bookmark", payload)
            if (sendPending(tx, waiting) == 1) pushed++ else pending = true
        }

        for (state in states.values) {
            if (state.deleted || state.localId in present) continue
            if (state.rev <= 0) {
                dao.upsertSyncState(state.copy(deleted = true, pendingJson = null, ackedAt = now()))
                continue
            }
            try {
                http.delete(LiseurSyncApi.deleteAnnotation(tx.baseUrl, state.localId, state.rev), tx.credentials)
                dao.upsertSyncState(state.copy(deleted = true, pendingJson = null, ackedAt = now()))
                pushed++
            } catch (e: LiseurSyncRejection) {
                if (e.code == LiseurSyncHttp.NOT_FOUND || e.code == LiseurSyncHttp.CONFLICT) {
                    dao.upsertSyncState(state.copy(deleted = true, pendingJson = null, ackedAt = now()))
                } else {
                    Log.w(TAG, "PDF annotation delete refused: ${e.code} ${e.error ?: ""}")
                    pending = true
                }
            } catch (e: IOException) {
                Log.w(TAG, "PDF annotation delete failed", e)
                throw e
            }
        }
        return pushed to pending
    }

    /** Writes the exact request body down before anything is sent. */
    private suspend fun stage(
        tx: Session,
        state: PdfAnnotationSyncState?,
        binding: PdfWorkBinding,
        wireId: String,
        kind: String,
        payload: JSONObject,
    ): PdfAnnotationSyncState {
        val body = JSONObject().put("annotations", JSONArray().put(payload)).toString()
        val waiting = (state ?: PdfAnnotationSyncState(tx.peerId, wireId, binding.bookId, binding.workId, kind))
            .copy(
                bookId = binding.bookId,
                workId = binding.workId,
                kind = kind,
                deleted = false,
                pendingJson = body,
            )
        dao.upsertSyncState(waiting)
        return waiting
    }

    private fun annotationPayload(
        binding: PdfWorkBinding,
        wireId: String,
        note: PdfAnnotationEntity,
        baseRev: Long,
    ): JSONObject {
        val locator = JSONObject()
            .put("format", "liseur-pdf")
            .put("v", 1)
            .put("page", note.page)
            .put("rects", JSONArray(PdfRectsCodec.encode(PdfRectsCodec.decode(note.rectsJson))))
        return JSONObject()
            .put("id", wireId)
            .put("base_rev", baseRev)
            .put("work_id", binding.workId)
            .put("edition_sha", binding.editionSha)
            // A passage note in this reader is anchored text with a body —
            // the server's "highlight" kind, never its anchorless "note".
            .put("kind", "highlight")
            .put("locator", locator)
            .put("excerpt", note.selectedText)
            .put("color", PdfAnnotationColors.token(note.color))
            .put("body", note.note)
            .put("client_ts", wireTime(note.updatedAt))
    }

    private fun bookmarkPayload(
        binding: PdfWorkBinding,
        wireId: String,
        bm: PdfBookmarkEntity,
        baseRev: Long,
    ): JSONObject {
        val locator = JSONObject()
            .put("format", "liseur-pdf")
            .put("v", 1)
            .put("page", bm.page)
            .put("offset", bm.offsetFraction)
        return JSONObject()
            .put("id", wireId)
            .put("base_rev", baseRev)
            .put("work_id", binding.workId)
            .put("edition_sha", binding.editionSha)
            .put("kind", "bookmark")
            .put("locator", locator)
            .put("excerpt", bm.title)
            .put("client_ts", wireTime(bm.createdAt))
    }

    private fun wireTime(ms: Long): String = java.time.Instant.ofEpochMilli(ms).toString()

    private fun parseWireTime(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        return runCatching { java.time.Instant.parse(value).toEpochMilli() }.getOrNull()
    }

    private companion object {
        const val TAG = "PdfAnnotationSync"
    }
}
