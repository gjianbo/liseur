package com.chmouel.liseur.data.liseursync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.BookFingerprintRow
import com.chmouel.liseur.data.db.ReadingProgress
import com.chmouel.liseur.data.db.WorkAlias
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdProgress
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdSyncEvent
import com.chmouel.liseur.data.markdown.MdSyncStore
import com.chmouel.liseur.data.markdown.MdSyncStream
import com.chmouel.liseur.data.markdown.MdSyncPushed
import com.chmouel.liseur.data.markdown.MdSyncStatus
import com.chmouel.liseur.data.remote.AccountWriteGate
import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.domain.FinishedOverride
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * One Markdown sync pass, end to end against a fake server.
 *
 * The three things this pins down are the ones a real server would only reveal
 * slowly: a fresh account starts from the snapshot rather than from zero, a
 * compacted cursor is rebuilt rather than replayed, and a shelf with no bound
 * Markdown book asks nothing at all.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdSyncRunnerTest {

    private lateinit var md: MdDatabase
    private lateinit var library: LiseurDatabase
    private lateinit var server: MockWebServer
    private lateinit var runner: MdSyncRunner
    private lateinit var accountGate: AccountWriteGate

    private val account = "acct-1"
    private val work = "work-a"
    private val bookId = "b1"

    @Before
    fun open() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
        library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        md.books().upsert(
            MdBook(bookId, "A book", "", "ZIP", rootPath = "/tmp/b1", chapterCount = 2),
        )
        md.chapters().upsertAll(
            listOf(
                MdChapter("c_0", bookId, orderSort = 0, ident = "ch0.md", title = "Ch 0",
                    markdown = "", html = "", anchor = "a0"),
                MdChapter("c_1", bookId, orderSort = 1, ident = "ch1.md", title = "Ch 1",
                    markdown = "", html = "", anchor = "a1"),
            ),
        )
        library.bookDao().upsert(
            Book(
                url = MdShelfBridge.urlFor(bookId),
                title = "A book",
                author = null,
                coverPath = null,
                source = MdShelfBridge.SOURCE,
                addedAt = 1000,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
            ),
        )
        server = MockWebServer().apply { start() }
        accountGate = AccountWriteGate()
        runner = MdSyncRunner(
            http = LiseurSyncHttp(),
            md = md,
            library = library,
            bookDao = library.bookDao(),
            identityDao = library.workIdentityDao(),
            deviceKey = { "device-1" },
            now = { 9_000 },
            gate = accountGate,
        )
    }

    @After
    fun close() {
        server.close()
        md.close()
        library.close()
    }

    private fun baseUrl() = server.url("/").toString().trimEnd('/')

    /**
     * Binds the shelf row to [work], the way an upload or a resolve does.
     *
     * Not another `upsert`: `books` is keyed by a synthetic id and only indexes
     * `url` uniquely, so a second upsert is ignored rather than replacing.
     */
    private suspend fun bind(work: String, confidence: String = WorkAlias.HIGH) {
        // The digest is what the server knows the book by; the pass refuses to
        // sync a book whose bytes it cannot name.
        library.workIdentityDao().upsert(
            BookFingerprintRow(
                bookUrl = MdShelfBridge.urlFor(bookId),
                sha256 = "sha-of-the-bundle",
                partialMd5 = "",
                fileSize = 0,
                fileModifiedAt = null,
                computedAt = 1,
            ),
        )
        // The server's name for the book is the alias; `remoteUuid` is only the
        // catalog's id and a Markdown row never has one.
        library.workIdentityDao().upsert(
            WorkAlias(
                bookUrl = MdShelfBridge.urlFor(bookId),
                peerId = account,
                workId = work,
                confidence = confidence,
                resolvedAt = 1,
            ),
        )
    }

    private fun heads(snapshotSeq: Long, ops: String = "[]") = MockResponse(
        code = 200,
        body = """{"ops":$ops,"furthest":[],"furthest_floors":{},"snapshot_seq":$snapshotSeq}""",
    )

    private fun op(seq: Long, path: String, clientTs: String = "2026-12-14T00:00:00Z"): String =
        JSONObject()
            .put("seq", seq)
            .put("op_id", "op-$seq")
            .put("work_id", work)
            .put("device_id", "phone-b")
            .put("client_ts", clientTs)
            .put("progression", 0.5)
            .put(
                "locator",
                JSONObject().put("type", "md").put("v", 1).put("path", path)
                    .put("anchor", "b:1:0.5").put("chapter_fraction", 0.5),
            )
            .toString()

    private fun statusOp(seq: Long, status: String): String =
        JSONObject()
            .put("seq", seq)
            .put("op_id", "status-$seq")
            .put("work_id", work)
            .put("device_id", "phone-b")
            .put("client_ts", "2026-12-14T00:00:05Z")
            .put("progression", 0.4)
            .put("kind", "status")
            .put("reading_status", status)
            .toString()

    /** An account whose cursor was already established by a previous build. */
    private suspend fun established(seq: Long) {
        val store = MdSyncStore(md)
        store.establish(account, MdSyncStream.POSITIONS, seq = seq, now = 1)
        store.markBaseline(account, 1)
    }

    private fun applied(workId: String, revision: Long, status: String = "applied") = MockResponse(
        code = 200,
        body = """{"results":[{"op_id":"${SyncOps.opIdFor("device-1", workId, revision)}","status":"$status"}]}""",
    )

    private fun changes(highWater: Long, ops: List<String>, hasMore: Boolean = false) = MockResponse(
        code = 200,
        body = """{"ops":[${ops.joinToString(",")}],"high_water":$highWater,
                  "has_more":$hasMore,"furthest_floors":{}}""",
    )

    @Test
    fun `a reconnect invalidates the epoch captured before the Markdown stage`() = runBlocking {
        bind(work)
        val oldEpoch = accountGate.epoch()
        accountGate.switching {}

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null, epoch = oldEpoch)

        assertEquals(0, server.requestCount)
        assertNull(md.sync().cursor(account, MdSyncStream.POSITIONS.wire))
    }

    @Test
    fun `a fresh account starts from the snapshot and then reads one page`() = runBlocking {
        bind(work)
        server.enqueue(heads(snapshotSeq = 10))
        server.enqueue(changes(highWater = 11, ops = listOf(op(11, "ch1.md"))))
        // The position that just landed is owed back to the account.
        server.enqueue(MockResponse(code = 200, body = "{}"))

        val pass = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertTrue("the page was the end of it", !pass.more)
        // Where the reader is, from the other device's words.
        assertEquals("c_1", md.progress().get(bookId)!!.chapterId)
        assertEquals("b:1:0.5", md.progress().get(bookId)!!.anchor)
        // And the cursor is where the page ended, not where the history began.
        assertEquals(11L, MdSyncStore(md).resumeFrom(account, MdSyncStream.POSITIONS))

        val first = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/v1/heads", first.url.encodedPath)
        val second = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/v1/changes", second.url.encodedPath)
        // The feed is read from the snapshot's sequence, not from zero: the
        // history before it is exactly what the snapshot just settled.
        assertEquals("10", second.url.queryParameter("since"))
    }

    @Test
    fun `a compacted cursor is rebuilt from the snapshot rather than replayed`() = runBlocking {
        bind(work)
        // A cursor planted far behind what the server still holds.
        established(3)
        server.enqueue(MockResponse(code = 410, body = """{"error":"resync_required"}"""))
        server.enqueue(heads(snapshotSeq = 40))
        server.enqueue(changes(highWater = 41, ops = listOf(op(41, "ch0.md"))))
        server.enqueue(MockResponse(code = 200, body = "{}"))

        val pass = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertFalseMore(pass)
        assertEquals("c_0", md.progress().get(bookId)!!.chapterId)
        assertEquals(41L, MdSyncStore(md).resumeFrom(account, MdSyncStream.POSITIONS))
        // 410 first, then the heads, then the feed from the snapshot.
        assertEquals("/v1/changes", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
        assertEquals("/v1/heads", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
        assertEquals("/v1/changes", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
    }

    @Test
    fun `a shelf with no bound book asks the server nothing`() = runBlocking {
        // No `bind`: the shelf row exists, the account has never heard of it.
        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        // No cursor, no request: the first book to be bound seeds the account
        // instead of this pass walking an account's whole history for nobody.
        assertNull(MdSyncStore(md).cursor(account, MdSyncStream.POSITIONS))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a position this device already sent is not sent again`() = runBlocking {
        bind(work)
        md.progress().upsert(MdProgress(bookId, "c_0", "b:0:0.1", updatedAt = 5_000))
        established(4)
        MdSyncStore(md).markPushed(account, bookId, revision = 5_000, now = 5_000)
        server.enqueue(changes(highWater = 4, ops = emptyList()))

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        // One read, no push: the same revision has already been accepted.
        assertEquals(1, server.requestCount)
        assertEquals("/v1/changes", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
    }

    @Test
    fun `an unknown work on push clears the stale alias and keeps the local checkpoint`() = runBlocking {
        bind(work)
        established(4)
        val store = MdSyncStore(md)
        store.seedIfUnwritten(account, bookId, 1)
        md.progress().upsert(MdProgress(bookId, "c_1", "b:0:0.1", updatedAt = 6_000))
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        server.enqueue(MockResponse(code = 400, body = """{"code":"unknown_work","work_id":"$work"}"""))

        val result = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, null)

        assertTrue(result.more)
        assertNull(library.workIdentityDao().alias(MdShelfBridge.urlFor(bookId), account))
        assertNull(store.pushedRevision(account, bookId))
        assertEquals(6_000L, md.progress().get(bookId)?.updatedAt)
    }

    @Test
    fun `a missing work head requests a fresh binding without pushing to it`() = runBlocking {
        bind(work)
        established(4)
        md.progress().upsert(MdProgress(bookId, "c_1", null, updatedAt = 6_000))
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        server.enqueue(MockResponse(code = 404, body = """{"error":"work not found"}"""))

        val result = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, null)

        assertTrue(result.more)
        assertNull(library.workIdentityDao().alias(MdShelfBridge.urlFor(bookId), account))
        assertEquals(6_000L, md.progress().get(bookId)?.updatedAt)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a generic 404 does not invalidate the cached work`() = runBlocking {
        bind(work)
        established(4)
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        server.enqueue(MockResponse(code = 404, body = "404 page not found"))

        val result = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, null)

        assertTrue("the refused head is reported", result.positionFailure is LiseurSyncRejection)
        assertEquals(work, library.workIdentityDao().alias(MdShelfBridge.urlFor(bookId), account)?.workId)
        assertTrue(MdSyncStore(md).seeds(account).any { it.workId == work })
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a stalled position page does not advance or report success`() = runBlocking {
        bind(work)
        established(4)
        server.enqueue(MockResponse(code = 200, body = """{"ops":[],"high_water":30,"has_more":true}"""))

        val result = runCatching { runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, null) }

        assertTrue(result.exceptionOrNull() is java.io.IOException)
        assertEquals(4L, MdSyncStore(md).resumeFrom(account, MdSyncStream.POSITIONS))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a new revision is pushed and remembered`() = runBlocking {
        bind(work)
        md.progress().upsert(MdProgress(bookId, "c_1", "b:2:0.5", updatedAt = 6_000))
        established(4)
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        // Bound after the snapshot, so its own head is read first.
        server.enqueue(
            MockResponse(
                code = 200,
                body = """{"ops":[],"furthest":[],"furthest_floor":0,"status":null}""",
            ),
        )
        server.enqueue(applied(work, 6_000))

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertEquals("/v1/changes", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
        assertEquals(
            "/v1/works/work-a/positions",
            server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath,
        )
        val push = server.takeRequest(5, TimeUnit.SECONDS)
        assertTrue("a push should have been sent", push != null)
        assertEquals("/v1/ops", push!!.url.encodedPath)
        assertEquals(6_000L, MdSyncStore(md).pushedRevision(account, bookId))
    }

    @Test
    fun `a book bound after the cursor exists is seeded from its own head`() = runBlocking {
        bind(work)
        // The account's cursor is already established, so the snapshot that
        // would have covered this book has long gone by.
        established(4)
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        server.enqueue(
            MockResponse(
                code = 200,
                body = """{"ops":[${op(2, "ch0.md")}],"furthest":[],"furthest_floor":0,"status":null}""",
            ),
        )
        server.enqueue(MockResponse(code = 200, body = "{}"))

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertEquals(
            "a position read from the work's own head",
            "c_0",
            md.progress().get(bookId)!!.chapterId,
        )
        assertTrue("the mark is spent once it lands", MdSyncStore(md).seeds(account).isEmpty())
        assertEquals("/v1/changes", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
        assertEquals(
            "/v1/works/work-a/positions",
            server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath,
        )
    }

    @Test
    fun `a seed reads the work's status acts and its ops newest first`() = runBlocking {
        bind(work)
        established(10)
        server.enqueue(changes(highWater = 10, ops = emptyList()))
        // The real shape: `status` is an array of acts, `ops` arrives newest
        // first. A seed that read `status` as an object would drop the choice,
        // and one that applied ops in wire order would finish on the older one.
        server.enqueue(
            MockResponse(
                code = 200,
                body = """{"ops":[${op(9, "ch1.md", "2026-12-14T00:00:09Z")},
                            ${op(8, "ch0.md", "2026-12-14T00:00:08Z")}],"furthest":[],
                          "furthest_floor":0,
                          "status":[{"seq":7,"op_id":"md-status","work_id":"$work",
                            "client_ts":"2026-12-14T00:00:00Z","progression":0.5,
                            "kind":"status","reading_status":"paused"}]}""",
            ),
        )
        server.enqueue(MockResponse(code = 200, body = "{}"))

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        // The newest op wins the place…
        assertEquals("c_1", md.progress().get(bookId)!!.chapterId)
        // …and the explicit choice landed rather than being dropped.
        assertEquals(
            FinishedOverride.PAUSED.ordinal,
            library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))!!.finishedOverride,
        )
    }

    @Test
    fun `a book is seeded once, not on every run`() = runBlocking {
        bind(work)
        established(4)
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        server.enqueue(
            MockResponse(
                code = 200,
                body = """{"ops":[],"furthest":[],"furthest_floor":0,"status":null}""",
            ),
        )
        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)
        assertEquals(2, server.requestCount)

        // Second run: the binding is known, so no second head is asked for.
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertEquals(3, server.requestCount)
    }

    @Test
    fun `a position that arrived this pass is not said back`() = runBlocking {
        bind(work)
        established(4)
        // Already seeded: this test is only about the echo.
        MdSyncStore(md).markPushed(account, bookId, revision = 0, now = 1)
        server.enqueue(changes(highWater = 5, ops = listOf(op(5, "ch1.md"))))

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        // One read and nothing else. Pushing it back would be a new op on this
        // device carrying the other phone's place and clock — which the server
        // would keep, and hand back to them as news.
        assertEquals(1, server.requestCount)
        assertEquals("c_1", md.progress().get(bookId)!!.chapterId)
        assertNull("nothing is owed for a place that arrived", MdSyncStore(md).pushedRevision(account, bookId)?.takeIf { it > 0 })
    }

    @Test
    fun `an older feed entry does not block pushing a newer local checkpoint`() = runBlocking {
        bind(work)
        established(4)
        MdSyncStore(md).seedIfUnwritten(account, bookId, 1)
        md.progress().upsert(MdProgress(bookId, "c_1", "b:0:0.1", updatedAt = 6_000))
        server.enqueue(changes(highWater = 5, ops = listOf(op(5, "ch0.md", clientTs = "1970-01-01T00:00:05Z"))))
        server.enqueue(applied(work, 6_000))

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertEquals("c_1", md.progress().get(bookId)?.chapterId)
        assertEquals(6_000L, MdSyncStore(md).pushedRevision(account, bookId))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `an empty feed repairs a checkpoint committed before shelf projection`() = runBlocking {
        bind(work)
        established(4)
        MdSyncStore(md).seedIfUnwritten(account, bookId, 1)
        md.progress().upsert(
            MdProgress(bookId, "c_1", "b:0:0.2", updatedAt = 6_000, origin = MdProgress.ORIGIN_REMOTE, chapterFraction = 0.5),
        )
        server.enqueue(changes(highWater = 4, ops = emptyList()))

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        val projected = library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))!!
        assertEquals(0.75, projected.totalProgression!!, 0.001)
        assertEquals(6_000L, projected.readAt)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a position drained from the staging table is not said back`() = runBlocking {
        bind(work)
        established(4)
        MdSyncStore(md).markPushed(account, bookId, revision = 0, now = 1)
        // An op that arrived while the book was still unbound, so the receiver
        // staged it. This pass is the one that drains it — and what it lands is
        // still the other phone's place, not something to say back.
        val payload = JSONObject()
            .put("seq", 5).put("op_id", "op-5").put("work_id", work)
            .put("client_ts", "2026-12-14T00:00:06Z").put("progression", 0.6)
            .put("device_id", "other-phone")
            .put("locator", JSONObject().put("type", "md").put("v", 1)
                .put("path", "ch0.md").put("anchor", "b:0:0.1"))
        MdSyncStore(md).inTransaction { dao ->
            MdSyncStore(md).insert(
                dao,
                MdSyncEvent(
                    accountKey = account,
                    stream = MdSyncStream.POSITIONS.wire,
                    seq = 5,
                    workId = work,
                    opId = "op-5",
                    kind = MdSyncEvent.KIND_POSITION,
                    payload = payload.toString(),
                    reason = MdSyncEvent.REASON_UNBOUND,
                    receivedAt = 1,
                ),
            )
        }
        server.enqueue(changes(highWater = 5, ops = emptyList()))

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertEquals("one read and no push", 1, server.requestCount)
        assertEquals("c_0", md.progress().get(bookId)!!.chapterId)
    }

    @Test
    fun `a guessed match is not a name to sync under`() = runBlocking {
        // A low-confidence resolve is one title and author away from a
        // different book with the same title. Syncing under it would move this
        // reader's place into that other book's file.
        bind(work, confidence = WorkAlias.LOW)

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertEquals("a guess must not even ask", 0, server.requestCount)
    }

    @Test
    fun `a book named only by its catalog id is not synced`() = runBlocking {
        // The regression that mattered on a device: nothing ever set the alias,
        // so the shelf was all `remoteUuid` and no `work_alias`, and the pass
        // returned in milliseconds having asked the server nothing.
        library.workIdentityDao().upsert(
            BookFingerprintRow(
                bookUrl = MdShelfBridge.urlFor(bookId),
                sha256 = "sha-of-the-bundle",
                partialMd5 = "",
                fileSize = 0,
                fileModifiedAt = null,
                computedAt = 1,
            ),
        )
        library.bookDao().linkToRemote(
            url = MdShelfBridge.urlFor(bookId),
            remoteUuid = "catalog-book-id",
            downloadHref = "",
            coverUrl = null,
            remoteUpdatedAt = 0,
        )

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertEquals("a catalog id is not a work id", 0, server.requestCount)
    }

    @Test
    fun `an unplaceable feed position leaves no seed and asks for no work head`() = runBlocking {
        bind(work)
        val store = MdSyncStore(md)
        established(4)
        // Already known to the push ledger, so no new-binding seed is planted.
        store.markPushed(account, bookId, revision = 0, now = 1)
        server.enqueue(changes(highWater = 5, ops = listOf(op(5, "a.md"))))

        val pass = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertTrue("the page was the end of it", !pass.more)
        assertEquals(1, pass.degraded)
        assertEquals(1, pass.skipped)
        assertTrue("a terminal skip does not ask for the work's head", store.seeds(account).isEmpty())
        assertEquals(1, server.requestCount)
        assertEquals("/v1/changes", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
        val waiting = store.events(account, MdSyncStream.POSITIONS).single()
        assertEquals(5L, waiting.seq)
        assertEquals(MdSyncEvent.REASON_UNPLACEABLE, waiting.reason)
        assertNull(md.progress().get(bookId))
    }

    @Test
    fun `an unplaceable head spends its seed and does not ask for the work again`() = runBlocking {
        bind(work)
        val store = MdSyncStore(md)
        established(4)
        store.markPushed(account, bookId, revision = 0, now = 1)
        store.needsSeed(account, work, MdSyncStore.SEED_NEW_BINDING, now = 1)
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        server.enqueue(
            MockResponse(
                code = 200,
                body = """{"ops":[${op(4, "a.md")}],"furthest":[],"furthest_floor":0,"status":null}""",
            ),
        )

        val pass = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertFalseMore(pass)
        assertEquals("no staged row was marked: the head is not in the staging table", 0, pass.degraded)
        assertEquals(0, pass.skipped)
        assertTrue("the head's terminal op spends the mark", store.seeds(account).isEmpty())
        assertNull(md.progress().get(bookId))
        assertEquals(2, server.requestCount)
        assertEquals("/v1/changes", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
        assertEquals(
            "/v1/works/work-a/positions",
            server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath,
        )

        // The next pass has no mark left, so it only reads the feed.
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)
        assertEquals(3, server.requestCount)
        assertEquals("/v1/changes", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
    }

    @Test
    fun `a blocked work still pushes what this device read`() = runBlocking {
        bind(work)
        val book2 = "b2"
        val work2 = "work-b"
        // A second bound work whose `md_book` row is gone: applying its staged
        // event hits the book-row race and keeps it pending and blocked.
        library.bookDao().upsert(
            Book(
                url = MdShelfBridge.urlFor(book2),
                title = "Gone book",
                author = null,
                coverPath = null,
                source = MdShelfBridge.SOURCE,
                addedAt = 1000,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
            ),
        )
        library.workIdentityDao().upsert(
            BookFingerprintRow(
                bookUrl = MdShelfBridge.urlFor(book2),
                sha256 = "sha-of-b2",
                partialMd5 = "",
                fileSize = 0,
                fileModifiedAt = null,
                computedAt = 1,
            ),
        )
        library.workIdentityDao().upsert(
            WorkAlias(
                bookUrl = MdShelfBridge.urlFor(book2),
                peerId = account,
                workId = work2,
                confidence = WorkAlias.HIGH,
                resolvedAt = 1,
            ),
        )
        val store = MdSyncStore(md)
        established(4)
        store.markPushed(account, bookId, revision = 0, now = 1)
        store.markPushed(account, book2, revision = 0, now = 1)
        md.progress().upsert(MdProgress(bookId, "c_1", "b:2:0.5", updatedAt = 6_000))
        store.inTransaction { dao ->
            store.insert(
                dao,
                MdSyncEvent(
                    accountKey = account,
                    stream = MdSyncStream.POSITIONS.wire,
                    seq = 5,
                    workId = work2,
                    opId = "op-5",
                    kind = MdSyncEvent.KIND_POSITION,
                    payload = op(5, "ch1.md", "2026-12-14T00:00:05Z"),
                    reason = MdSyncEvent.REASON_PENDING,
                    receivedAt = 1,
                ),
            )
        }
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        server.enqueue(applied(work, 6_000))

        val pass = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertFalseMore(pass)
        assertEquals(0, pass.degraded)
        assertEquals(2, server.requestCount)
        assertEquals("/v1/changes", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
        val post = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/v1/ops", post.url.encodedPath)
        val ops = JSONObject(post.body!!.utf8()).getJSONArray("ops")
        assertEquals("exactly one op for the one unpushed book", 1, ops.length())
        val pushed = ops.getJSONObject(0)
        assertEquals(work, pushed.getString("work_id"))
        val locator = pushed.getJSONObject("locator")
        assertEquals("ch1.md", locator.getString("path"))
        assertEquals("b:2:0.5", locator.getString("anchor"))
        assertEquals(SyncOps.formatTime(6_000), pushed.getString("client_ts"))
        assertEquals(6_000L, store.pushedRevision(account, bookId))
        assertEquals(
            "the other work's staged row is still blocked and untouched",
            MdSyncEvent.REASON_PENDING,
            store.events(account, MdSyncStream.POSITIONS).single().reason,
        )
    }

    @Test
    fun `a page with more behind it resumes from its own last sequence`() = runBlocking {
        bind(work)
        established(10)
        server.enqueue(
            changes(highWater = 100, ops = listOf(op(11, "ch0.md"), op(12, "ch1.md")), hasMore = true),
        )
        server.enqueue(changes(highWater = 13, ops = listOf(op(13, "ch1.md"))))
        server.enqueue(applied(work, 9_000))

        val pass = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertFalseMore(pass)
        assertEquals(13L, MdSyncStore(md).resumeFrom(account, MdSyncStream.POSITIONS))
        assertEquals("/v1/changes", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
        val second = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/v1/changes", second.url.encodedPath)
        assertEquals("the next page starts at this page's last seq, not the feed's end", "12", second.url.queryParameter("since"))
    }

    @Test
    fun `a book-scoped run still applies another bound book's op`() = runBlocking {
        bind(work)
        val otherWork = "work-b"
        val otherBook = "b2"
        md.books().upsert(MdBook(otherBook, "Another book", "", "ZIP", rootPath = "/tmp/b2", chapterCount = 1))
        md.chapters().upsertAll(
            listOf(
                MdChapter("c_b0", otherBook, orderSort = 0, ident = "other.md", title = "Other",
                    markdown = "", html = "", anchor = "ob0"),
            ),
        )
        library.bookDao().upsert(
            Book(
                url = MdShelfBridge.urlFor(otherBook),
                title = "Another book",
                author = null,
                coverPath = null,
                source = MdShelfBridge.SOURCE,
                addedAt = 1000,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
            ),
        )
        library.workIdentityDao().upsert(
            BookFingerprintRow(
                bookUrl = MdShelfBridge.urlFor(otherBook), sha256 = "sha-other", partialMd5 = "",
                fileSize = 0, fileModifiedAt = null, computedAt = 1,
            ),
        )
        library.workIdentityDao().upsert(
            WorkAlias(
                bookUrl = MdShelfBridge.urlFor(otherBook), peerId = account, workId = otherWork,
                confidence = WorkAlias.HIGH, resolvedAt = 1,
            ),
        )
        established(10)
        val store = MdSyncStore(md)
        store.seedIfUnwritten(account, bookId, 1)
        store.seedIfUnwritten(account, otherBook, 1)
        val otherOp = JSONObject(op(11, "other.md")).put("work_id", otherWork).toString()
        server.enqueue(changes(highWater = 11, ops = listOf(otherOp)))

        runner.sync(
            baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null,
            onlyBookUrl = MdShelfBridge.urlFor(bookId),
        )

        // The signal names one book, but the account cursor moved past every
        // work's seq: the other bound book's place must have been applied.
        assertEquals("c_b0", md.progress().get(otherBook)?.chapterId)
    }

    @Test
    fun `an upgrade rebuilds the baseline and keeps a confirmed push`() = runBlocking {
        bind(work)
        val store = MdSyncStore(md)
        // A cursor written by the buggy build: no baseline marker.
        store.establish(account, MdSyncStream.POSITIONS, seq = 4, now = 1)
        store.confirmPushed(account, bookId, revision = 5_000, opId = "op-old", now = 5_000)
        server.enqueue(heads(snapshotSeq = 20))
        server.enqueue(changes(highWater = 20, ops = emptyList()))

        runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertEquals("/v1/heads", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)
        assertTrue(store.baselineRebuilt(account))
        // Revision 0 used to be written over every seeded book; a real
        // confirmation is not something a rebuild may erase.
        val kept = store.pushed(account, bookId)!!
        assertEquals(5_000L, kept.revision)
        assertEquals("op-old", kept.opId)
        assertEquals(MdSyncPushed.STATE_CONFIRMED, kept.state)
    }

    @Test
    fun `a conflict is retried under a fresh op id after the work head`() = runBlocking {
        bind(work)
        md.progress().upsert(MdProgress(bookId, "c_1", "b:2:0.5", updatedAt = 6_000))
        val store = MdSyncStore(md)
        established(4)
        val originalId = SyncOps.opIdFor("device-1", work, 6_000)
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        server.enqueue(MockResponse(code = 200, body = """{"ops":[],"status":null}"""))
        server.enqueue(
            MockResponse(
                code = 200,
                body = """{"results":[{"op_id":"$originalId","status":"conflict"}]}""",
            ),
        )

        val first = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertTrue("a conflict asks for another run", first.more)
        assertEquals(MdSyncPushed.STATE_CONFLICT, store.pushed(account, bookId)!!.state)

        // Next pass: the work head settles the conflict and the same position
        // is sent under a fresh op id, because the refused id is taken.
        val retryId = SyncOps.opIdFor("md-retry:$originalId", work, 6_000)
        server.enqueue(changes(highWater = 4, ops = emptyList()))
        server.enqueue(MockResponse(code = 200, body = """{"ops":[],"status":null}"""))
        server.enqueue(
            MockResponse(
                code = 200,
                body = """{"results":[{"op_id":"$retryId","status":"applied"}]}""",
            ),
        )
        val second = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertFalseMore(second)
        val recorded = store.pushed(account, bookId)!!
        assertEquals(MdSyncPushed.STATE_CONFIRMED, recorded.state)
        assertEquals(retryId, recorded.opId)
        assertEquals(6_000L, recorded.revision)

        val requests = generateSequence { server.takeRequest(200, TimeUnit.MILLISECONDS) }.toList()
        assertEquals(2, requests.count { it.url.encodedPath == "/v1/changes" })
        assertEquals(2, requests.count { it.url.encodedPath == "/v1/works/work-a/positions" })
        val ops = requests
            .filter { it.url.encodedPath == "/v1/ops" }
            .map { JSONObject(it.body!!.utf8()).getJSONArray("ops").getJSONObject(0) }
        assertEquals(2, ops.size)
        assertEquals(originalId, ops[0].getString("op_id"))
        assertEquals(retryId, ops[1].getString("op_id"))
        for (field in listOf("work_id", "edition_sha", "client_ts", "progression")) {
            assertEquals(ops[0].opt(field), ops[1].opt(field))
        }
        assertEquals(ops[0].getJSONObject("locator").toString(), ops[1].getJSONObject("locator").toString())
    }

    @Test
    fun `a status act waits in staging until the local choice settles`() = runBlocking {
        bind(work)
        established(4)
        val store = MdSyncStore(md)
        store.seedIfUnwritten(account, bookId, 1)
        val url = MdShelfBridge.urlFor(bookId)
        library.readingProgressDao().upsert(
            ReadingProgress(
                url, "{}", 0.4, updatedAt = 5_000,
                finishedOverride = FinishedOverride.WANT_TO_READ.ordinal,
                statusRevision = 1,
            ),
        )
        server.enqueue(changes(highWater = 5, ops = listOf(statusOp(5, "paused"))))

        val first = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertFalseMore(first)
        assertEquals(
            FinishedOverride.WANT_TO_READ.ordinal,
            library.readingProgressDao().get(url)!!.finishedOverride,
        )
        assertNull(md.sync().appliedStatus(account, work))
        val staged = store.events(account, MdSyncStream.POSITIONS)
        assertEquals(1, staged.size)
        assertEquals(MdSyncEvent.KIND_STATUS, staged.single().kind)

        library.syncPeerStateDao().settleStatus(url, account, 1)
        server.enqueue(changes(highWater = 5, ops = emptyList()))
        val second = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertFalseMore(second)
        assertEquals(
            FinishedOverride.PAUSED.ordinal,
            library.readingProgressDao().get(url)!!.finishedOverride,
        )
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        assertEquals(5L, md.sync().appliedStatus(account, work)?.seq)
    }

    @Test
    fun `a lower snapshot resets the old sequence space and uploads the local position again`() = runBlocking {
        bind(work)
        established(40)
        val store = MdSyncStore(md)
        store.confirmPushed(account, bookId, revision = 6_000, opId = "old-op", now = 1)
        md.progress().upsert(MdProgress(bookId, "c_1", "b:2:0.5", updatedAt = 6_000))
        val url = MdShelfBridge.urlFor(bookId)
        library.readingProgressDao().upsert(
            ReadingProgress(
                url, "{}", 0.4, updatedAt = 6_000,
                finishedOverride = FinishedOverride.PAUSED.ordinal,
                statusRevision = 2,
            ),
        )
        library.syncPeerStateDao().settleStatus(url, account, 2)
        store.inTransaction { dao ->
            store.insert(
                dao,
                MdSyncEvent(
                    accountKey = account,
                    stream = MdSyncStream.POSITIONS.wire,
                    seq = 39,
                    workId = work,
                    opId = "old",
                    kind = MdSyncEvent.KIND_POSITION,
                    payload = "{}",
                    reason = MdSyncEvent.REASON_PENDING,
                    receivedAt = 1,
                ),
            )
        }
        md.sync().putAppliedStatus(MdSyncStatus(account, work, bookId, 39))
        server.enqueue(changes(highWater = 10, ops = emptyList()))
        server.enqueue(heads(snapshotSeq = 10))
        server.enqueue(changes(highWater = 10, ops = emptyList()))
        server.enqueue(applied(work, 6_000))

        val pass = runner.sync(baseUrl(), RemoteCredentials.Anonymous, account, serverDeviceId = null)

        assertFalseMore(pass)
        assertEquals(10L, store.resumeFrom(account, MdSyncStream.POSITIONS))
        assertTrue(store.events(account, MdSyncStream.POSITIONS).isEmpty())
        assertNull(md.sync().appliedStatus(account, work))
        assertEquals(0L, library.syncPeerStateDao().get(url, account)?.ackedStatusRevision ?: 0L)
        val pushed = store.pushed(account, bookId)!!
        assertEquals(MdSyncPushed.STATE_CONFIRMED, pushed.state)
        assertEquals(6_000L, pushed.revision)
        assertEquals(0.5, md.progress().get(bookId)!!.chapterFraction!!, 1e-9)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `a locally accepted status records its server sequence`() = runBlocking {
        bind(work)

        runner.recordLocalStatusAccepted(
            accountKey = account,
            bookUrl = MdShelfBridge.urlFor(bookId),
            workId = work,
            seq = 12,
            epoch = accountGate.epoch(),
        )

        assertEquals(12L, md.sync().appliedStatus(account, work)?.seq)
    }

    private fun assertFalseMore(pass: MdSyncPass) =
        assertTrue("expected the run to finish: ${pass.more}", !pass.more)
}
