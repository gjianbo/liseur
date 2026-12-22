package com.chmouel.liseur.data.liseursync

import android.content.Context
import androidx.room.Room
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.BookFingerprintRow
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.WorkAlias
import com.chmouel.liseur.data.markdown.MdAnnotationCursor
import com.chmouel.liseur.data.markdown.MdAnnotationRepository
import com.chmouel.liseur.data.markdown.MdAnnotationSync
import com.chmouel.liseur.data.markdown.MdAnnotationWork
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdWireId
import com.chmouel.liseur.data.remote.RemoteCredentials
import java.net.InetAddress
import java.util.Collections
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared fixture for the Markdown annotation sync tests.
 *
 * A Robolectric in-memory `mdbooks.db` and library, a bound Markdown book, and
 * a MockWebServer whose dispatcher routes by path: the annotation feed and
 * live sets answer from their own queues (with honest defaults for rounds a
 * test is not about), pushes and deletes take the queued answer or a test's
 * own responder. Every request is kept for shape and order assertions.
 */
internal class MdAnnotationTestHarness(
    private val context: Context,
    val account: String = "acct-1",
    val device: String = "device-a",
    val work: String = "work-a",
    val bookId: String = "b1",
    val sha: String = "sha-of-the-bundle",
) {

    lateinit var md: MdDatabase
    lateinit var library: LiseurDatabase
    lateinit var server: MockWebServer

    var clock = NOW
    var ours = true
    var defaultHighWater = 10L
    var pushCounter = 5L

    val queue = ArrayDeque<MockResponse>()
    val feedQueue = ArrayDeque<MockResponse>()
    val liveSetQueue = ArrayDeque<MockResponse>()
    var feedResponder: ((Long) -> MockResponse)? = null
    var pushResponder: ((JSONArray) -> MockResponse)? = null
    var beforePush: ((RecordedRequest) -> Unit)? = null
    var beforeDelete: ((RecordedRequest) -> Unit)? = null
    var beforeLiveSet: ((RecordedRequest) -> Unit)? = null
    var beforeFeed: ((RecordedRequest) -> Unit)? = null
    val requests: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())

    fun open(bindDefault: Boolean = true) {
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
        library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = route(request)
        }
        runBlocking {
            seedBook(bookId)
            if (bindDefault) bind(bookId, work, sha)
        }
    }

    fun close() {
        server.close()
        md.close()
        library.close()
    }

    fun baseUrl(): String = server.url("/").toString().trimEnd('/')

    private suspend fun seedBook(bookId: String, importedAt: Long = 1_000L) {
        val c1 = if (bookId == "b1") "c1" else "c1_$bookId"
        val c2 = if (bookId == "b1") "c2" else "c2_$bookId"
        md.books().upsert(
            MdBook(
                bookId, "A book $bookId", "", "ZIP", rootPath = "/tmp/$bookId",
                chapterCount = 2, importedAt = importedAt,
            ),
        )
        md.chapters().upsertAll(
            listOf(
                MdChapter(c1, bookId, orderSort = 0, ident = "chapters/01.md", title = "One", markdown = "", html = "", anchor = "a0"),
                MdChapter(c2, bookId, orderSort = 1, ident = "chapters/02.md", title = "Two", markdown = "", html = "", anchor = "a1"),
            ),
        )
        library.bookDao().upsert(
            Book(
                url = MdShelfBridge.urlFor(bookId),
                title = "A book $bookId",
                author = null,
                coverPath = null,
                source = MdShelfBridge.SOURCE,
                addedAt = 1000,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
            ),
        )
    }

    suspend fun bind(bookId: String, workId: String, editionSha: String, peer: String = account) {
        library.workIdentityDao().upsert(
            BookFingerprintRow(
                bookUrl = MdShelfBridge.urlFor(bookId),
                sha256 = editionSha,
                partialMd5 = "",
                fileSize = 0,
                fileModifiedAt = null,
                computedAt = 1,
            ),
        )
        library.workIdentityDao().upsert(
            WorkAlias(
                bookUrl = MdShelfBridge.urlFor(bookId),
                peerId = peer,
                workId = workId,
                confidence = WorkAlias.HIGH,
                resolvedAt = 1,
            ),
        )
    }

    suspend fun addBook(bookId: String, workId: String, editionSha: String = sha) {
        seedBook(bookId)
        bind(bookId, workId, editionSha)
    }

    fun repo(key: String? = device, account: String? = null): MdAnnotationRepository =
        MdAnnotationRepository(md, deviceKey = { key }, now = { clock }, currentAccount = { account })

    suspend fun sync(
        onlyBookUrl: String? = null,
        accountKey: String = account,
        credentials: RemoteCredentials = RemoteCredentials.Anonymous,
    ): MdAnnotationReport = MdAnnotationSync(
        md = md,
        library = library,
        bookDao = library.bookDao(),
        identityDao = library.workIdentityDao(),
        deviceKey = { device },
        http = LiseurSyncHttp(),
        now = { clock },
        stillOurs = { _, _ -> ours },
    ).sync(baseUrl(), credentials, accountKey, onlyBookUrl)

    fun runner(): MdSyncRunner = MdSyncRunner(
        http = LiseurSyncHttp(),
        md = md,
        library = library,
        bookDao = library.bookDao(),
        identityDao = library.workIdentityDao(),
        deviceKey = { device },
        now = { clock },
        annotations = MdAnnotationSync(
            md = md,
            library = library,
            bookDao = library.bookDao(),
            identityDao = library.workIdentityDao(),
            deviceKey = { device },
            http = LiseurSyncHttp(),
            now = { clock },
            stillOurs = { _, _ -> ours },
        ),
    )

    /** Removes a book's download the way the app does, keeping its marks and sync rows. */
    suspend fun forgetBooks(bookId: String) {
        com.chmouel.liseur.data.markdown.MdImporter(context, library.bookDao(), md)
            .forgetBooks(listOf(MdShelfBridge.urlFor(bookId)))
    }

    /**
     * Brings a removed book's download back under the same book id (same SHA
     * re-download), with a fresh import timestamp on md_book.
     */
    suspend fun reimportBook(bookId: String = this.bookId, importedAt: Long = clock + 1_000L) {
        seedBook(bookId, importedAt)
    }

    // -- Requests ----------------------------------------------------------

    private fun route(request: RecordedRequest): MockResponse {
        requests += request
        val path = request.url.encodedPath
        return when {
            request.method == "GET" && path.startsWith("/v1/works/") && path.endsWith("/annotations") -> {
                beforeLiveSet?.invoke(request)
                liveSetQueue.removeFirstOrNull() ?: runBlocking { agreedLiveSet(workIdFrom(path)) }
            }

            path == "/v1/annotations/changes" -> {
                beforeFeed?.invoke(request)
                val since = request.url.queryParameter("since")?.toLongOrNull() ?: 0L
                feedResponder?.invoke(since) ?: feedQueue.removeFirstOrNull() ?: defaultFeed(since)
            }

            request.method == "POST" && path == "/v1/annotations" -> {
                beforePush?.invoke(request)
                val body = request.body!!.utf8()
                val array = JSONObject(body).getJSONArray("annotations")
                pushResponder?.invoke(array)
                    ?: queue.removeFirstOrNull()
                    ?: MockResponse(code = 500, body = "no push response queued")
            }

            request.method == "DELETE" && path.startsWith("/v1/annotations/") -> {
                beforeDelete?.invoke(request)
                queue.removeFirstOrNull() ?: MockResponse(code = 500, body = "no delete response queued")
            }

            else -> queue.removeFirstOrNull()
                ?: MockResponse(code = 500, body = "unexpected ${request.method} ${request.target}")
        }
    }

    private fun workIdFrom(path: String): String =
        path.removePrefix("/v1/works/").removeSuffix("/annotations")

    private fun defaultFeed(since: Long): MockResponse {
        val hw = defaultHighWater
        val next = maxOf(since, hw)
        return json("""{"annotations":[],"high_water":$hw,"has_more":false,"next_since":$next}""")
    }

    private suspend fun agreedLiveSet(workId: String): MockResponse {
        val rows = md.annotationSync().syncFor(account).filter { it.workId == workId && it.rev >= 1 }
        val out = rows.mapNotNull { recordFor(it) }
        return json("""{"annotations":[${out.joinToString(",")}]}""")
    }

    private suspend fun recordFor(row: MdAnnotationSync): String? {
        val note = md.notes().byWireId(row.wireId)
        val mark = md.bookmarks().byWireId(row.wireId)
        val chapters = md.chapters().list(row.bookId)
        if ((note != null || mark != null) && chapters.isNotEmpty()) {
            val chapterId = note?.chapterId ?: mark!!.chapterId
            val idx = chapters.indexOfFirst { it.chapterId == chapterId }.let { if (it < 0) 0 else it }
            val item = if (note != null) {
                MdAnnotationWire.item(note, row.workId, sha, row.rev, idx, chapters.size, device)
            } else {
                MdAnnotationWire.item(mark!!, row.workId, sha, row.rev, idx, chapters.size, device)
            }
            if (item != null) {
                val obj = JSONObject(item.json)
                obj.put("rev", row.rev).put("seq", row.seq).put("device_id", device)
                return obj.toString()
            }
        }
        return JSONObject()
            .put("id", row.wireId).put("rev", row.rev).put("seq", row.seq)
            .put("work_id", row.workId).put("kind", "highlight")
            .put(
                "locator",
                JSONObject().put("type", "md").put("v", 1).put("path", "chapters/01.md").put("anchor", "r:1:2"),
            )
            .put("excerpt", "the passage").put("color", "yellow")
            .put("client_ts", "2026-12-20T00:00:10.000000Z")
            .toString()
    }

    // -- Request views -----------------------------------------------------

    fun snapshot(): List<RecordedRequest> = requests.toList()

    fun pushBodies(): List<String> = snapshot()
        .filter { it.method == "POST" && it.url.encodedPath == "/v1/annotations" }
        .map { it.body!!.utf8() }

    fun deleteRequests(): List<RecordedRequest> = snapshot()
        .filter { it.method == "DELETE" && it.url.encodedPath.startsWith("/v1/annotations/") }

    fun feedRequests(): List<RecordedRequest> = snapshot()
        .filter { it.url.encodedPath == "/v1/annotations/changes" }

    fun liveSetRequests(): List<RecordedRequest> = snapshot()
        .filter { it.method == "GET" && it.url.encodedPath.startsWith("/v1/works/") && it.url.encodedPath.endsWith("/annotations") }

    // -- Responses ---------------------------------------------------------

    fun json(body: String): MockResponse = MockResponse(code = 200, body = body)

    fun pushResults(vararg entries: String): MockResponse =
        json("""{"results":[${entries.joinToString(",")}]}""")

    fun applied(id: String, rev: Long, seq: Long): MockResponse =
        pushResults("""{"id":"$id","status":"applied","rev":$rev,"seq":$seq}""")

    fun duplicate(id: String, rev: Long, seq: Long): MockResponse =
        pushResults("""{"id":"$id","status":"duplicate","rev":$rev,"seq":$seq}""")

    /** The top-level answer a DELETE returns on success (or on an already-swept tombstone). */
    fun deleteApplied(id: String, rev: Long, seq: Long, status: String = "applied"): MockResponse =
        json("""{"id":"$id","status":"$status","rev":$rev,"seq":$seq}""")

    /** Answers every push with applied results for the items it carried. */
    fun autoApplied(rev: Long = 1): (JSONArray) -> MockResponse = { array ->
        val entries = (0 until array.length()).joinToString(",") { index ->
            val id = array.getJSONObject(index).getString("id")
            """{"id":${JSONObject.quote(id)},"status":"applied","rev":$rev,"seq":${pushCounter++}}"""
        }
        json("""{"results":[$entries]}""")
    }

    fun changesBody(
        records: List<String>,
        highWater: Long,
        hasMore: Boolean = false,
        nextSince: Long? = null,
    ): String {
        val out = StringBuilder()
        out.append("""{"annotations":[${records.joinToString(",")}],"high_water":$highWater,"has_more":$hasMore""")
        if (nextSince != null) out.append(""","next_since":$nextSince""")
        out.append("}")
        return out.toString()
    }

    fun liveBody(vararg records: String): String = """{"annotations":[${records.joinToString(",")}]}"""

    fun recordJson(
        id: String,
        rev: Long = 1,
        seq: Long = 1,
        workId: String = work,
        kind: String = "highlight",
        path: String = "chapters/01.md",
        anchor: String = "r:1:2",
        excerpt: String = "the passage",
        color: String? = "yellow",
        body: String? = null,
        editionSha: String? = sha,
        clientTs: String = "2026-12-20T00:00:10.000000Z",
        progression: Double? = null,
    ): String {
        val obj = JSONObject()
            .put("id", id).put("rev", rev).put("seq", seq)
            .put("work_id", workId).put("kind", kind)
            .put("device_id", "phone-b")
            .put("client_ts", clientTs).put("updated_at", clientTs)
            .put("locator", JSONObject().put("type", "md").put("v", 1).put("path", path).put("anchor", anchor))
        if (editionSha != null) obj.put("edition_sha", editionSha)
        if (excerpt.isNotEmpty()) obj.put("excerpt", excerpt)
        if (kind == "highlight" && !color.isNullOrEmpty()) obj.put("color", color)
        if (!body.isNullOrEmpty()) obj.put("body", body)
        if (progression != null) obj.put("progression", progression)
        return obj.toString()
    }

    fun tombstoneJson(id: String, rev: Long, seq: Long, deletedAt: String = "2026-12-20T00:00:20.000000Z"): String =
        JSONObject()
            .put("id", id).put("rev", rev).put("seq", seq)
            .put("deleted", true).put("deleted_at", deletedAt).put("updated_at", deletedAt)
            .toString()

    // -- Database seeds ----------------------------------------------------

    suspend fun seedCursor(
        highWater: Long = 10,
        nextSince: Long = highWater,
        reconciledAt: Long = clock,
        workId: String? = work,
        workReconciledAt: Long = reconciledAt,
    ) {
        md.annotationSync().putCursor(MdAnnotationCursor(account, highWater, nextSince, reconciledAt))
        if (workId != null) md.annotationSync().putWork(MdAnnotationWork(account, workId, workReconciledAt))
    }

    suspend fun seedSyncRow(
        wireId: String,
        accountKey: String = account,
        bookId: String = this.bookId,
        workId: String = work,
        rev: Long = 1,
        seq: Long = 5,
        acked: String? = null,
        pendingKind: String? = null,
        pendingJson: String? = null,
        pendingRev: Long = 0,
        pendingFingerprint: String? = null,
        rejectedFingerprint: String? = null,
        retryNotBefore: Long = 0,
    ) {
        md.annotationSync().upsertSync(
            MdAnnotationSync(
                accountKey = accountKey,
                wireId = wireId,
                bookId = bookId,
                workId = workId,
                rev = rev,
                seq = seq,
                ackedFingerprint = acked,
                pendingKind = pendingKind,
                pendingJson = pendingJson,
                pendingRev = pendingRev,
                pendingFingerprint = pendingFingerprint,
                rejectedFingerprint = rejectedFingerprint,
                retryNotBefore = retryNotBefore,
                updatedAt = clock,
            ),
        )
    }

    private fun pathFor(bookId: String, chapterId: String): String? = when {
        chapterId.isEmpty() -> null
        chapterId.endsWith("c2") || chapterId == "c2" || chapterId.contains("_c2") || chapterId.contains("c2_") -> "chapters/02.md"
        else -> "chapters/01.md"
    }

    private fun titleFor(chapterId: String): String? = when {
        chapterId.isEmpty() -> null
        chapterId.contains("c2") -> "Two"
        else -> "One"
    }

    suspend fun seedNote(
        noteId: String = "h_local",
        bookId: String = this.bookId,
        chapterId: String = "c1",
        anchor: String = "r:1:2",
        selected: String = "the passage",
        note: String? = null,
        kind: String = if (note == null) "HIGHLIGHT" else "NOTE",
        tint: String? = "YELLOW",
        updatedAt: Long = clock,
        createdAt: Long = updatedAt,
        wireId: String? = MdWireId.forNote(device, noteId),
        chapterPath: String? = pathFor(bookId, chapterId),
        chapter: String? = titleFor(chapterId),
        ownerAccount: String? = null,
    ): MdNote {
        val row = MdNote(
            noteId = noteId,
            bookId = bookId,
            chapterId = chapterId,
            anchor = anchor,
            kind = kind,
            selectedText = selected,
            note = note,
            tint = tint,
            chapter = chapter,
            createdAt = createdAt,
            updatedAt = updatedAt,
            wireId = wireId,
            chapterPath = chapterPath,
            ownerAccount = ownerAccount,
        )
        md.notes().upsert(row)
        return row
    }

    suspend fun seedBookmark(
        bookmarkId: String = "b_local",
        bookId: String = this.bookId,
        chapterId: String = "c1",
        anchor: String = "b:1:0.5",
        text: String? = "a ribbon",
        createdAt: Long = clock,
        wireId: String? = null,
        chapterPath: String? = pathFor(bookId, chapterId),
        ownerAccount: String? = null,
    ): MdBookmark {
        val row = MdBookmark(
            bookId = bookId,
            chapterId = chapterId,
            anchor = anchor,
            createdAt = createdAt,
            text = text,
            chapter = titleFor(chapterId),
            wireId = wireId,
            chapterPath = chapterPath,
            bookmarkId = bookmarkId,
            ownerAccount = ownerAccount,
        )
        md.bookmarks().upsert(row)
        return row
    }

    suspend fun fp(note: MdNote, workId: String = work): String? {
        val chapters = md.chapters().list(note.bookId)
        val idx = chapters.indexOfFirst { it.chapterId == note.chapterId }.let { if (it < 0) 0 else it }
        return MdAnnotationWire.fingerprint(note, workId, idx, chapters.size)
    }

    suspend fun fp(bookmark: MdBookmark, workId: String = work): String? {
        val chapters = md.chapters().list(bookmark.bookId)
        val idx = chapters.indexOfFirst { it.chapterId == bookmark.chapterId }.let { if (it < 0) 0 else it }
        return MdAnnotationWire.fingerprint(bookmark, workId, idx, chapters.size)
    }

    /** Seeds one confirmed highlight (rev=1, seq=5, acked = its own fingerprint). */
    suspend fun confirmedHighlight(
        noteId: String = "h_confirmed",
        anchor: String = "r:1:2",
        selected: String = "the passage",
        tint: String = "YELLOW",
        chapterId: String = "c1",
        rev: Long = 1,
        seq: Long = 5,
        ownerAccount: String? = null,
    ): MdNote {
        val note = seedNote(
            noteId = noteId, chapterId = chapterId, anchor = anchor, selected = selected, tint = tint,
            ownerAccount = ownerAccount,
        )
        val wire = MdWireId.forNote(device, noteId)
        md.notes().setWireIdIfUnset(noteId, wire)
        val stored = md.notes().get(noteId)!!
        seedSyncRow(wireId = wire, rev = rev, seq = seq, acked = fp(stored))
        return stored
    }

    /** The fingerprint a live server copy would have once landed on this book. */
    suspend fun serverCopyFingerprint(recordJson: String, existing: MdNote? = null, bookId: String = this.bookId): String? {
        val record = (MdAnnotationWire.record(JSONObject(recordJson)) as MdAnnotationWire.RecordOutcome.Accepted).record
        val chapter = record.locator?.path?.let { md.chapters().byIdent(bookId, it) }
            ?.let { MdAnnotationWire.ResolvedChapter(it.chapterId, it.title) }
        val note = MdAnnotationWire.noteFrom(record, bookId, existing, chapter, existing?.noteId ?: record.id) ?: return null
        val chapters = md.chapters().list(bookId)
        val idx = chapters.indexOfFirst { it.chapterId == note.chapterId }.let { if (it < 0) 0 else it }
        return MdAnnotationWire.fingerprint(note, record.workId ?: work, idx, chapters.size)
    }

    companion object {
        const val NOW = 1_700_000_000_000L
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
