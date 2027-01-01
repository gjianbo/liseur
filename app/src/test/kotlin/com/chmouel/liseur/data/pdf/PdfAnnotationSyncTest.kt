package com.chmouel.liseur.data.pdf

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.WorkAlias
import com.chmouel.liseur.data.liseursync.LiseurSyncHttp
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Drives the PDF annotation pass against a MockWebServer speaking the
 * liseur-sync annotation protocol: the same request paths, the same result
 * shapes the server tests exercise.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PdfAnnotationSyncTest {
    private lateinit var context: Application
    private lateinit var pdf: PdfBooksDatabase
    private lateinit var library: LiseurDatabase
    private lateinit var server: MockWebServer
    private lateinit var repository: PdfAnnotationRepository

    private var clock = 1_700_000_000_000L
    private var seq = 100L
    private val sha = "a".repeat(64)
    private val work = "work-pdf-1"
    private val peer = "acct-1"
    private val requests: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())
    private val feedItems = mutableListOf<JSONObject>()
    private val pushQueue = ArrayDeque<String>()
    private val deleteQueue = ArrayDeque<String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        pdf = Room.inMemoryDatabaseBuilder(context, PdfBooksDatabase::class.java).build()
        library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        repository = PdfAnnotationRepository(pdf.pdfDao())
        server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = route(request)
        }
        runBlocking {
            library.bookDao().upsert(
                Book(
                    url = PdfShelfBridge.urlFor(sha),
                    title = "A PDF",
                    author = null,
                    coverPath = null,
                    source = PdfShelfBridge.SOURCE,
                    addedAt = 1_000,
                    lastOpenedAt = null,
                    downloadState = DownloadState.DOWNLOADED,
                ),
            )
            library.workIdentityDao().upsert(
                WorkAlias(
                    bookUrl = PdfShelfBridge.urlFor(sha),
                    peerId = peer,
                    workId = work,
                    confidence = WorkAlias.HIGH,
                    resolvedAt = 1,
                ),
            )
            pdf.pdfDao().upsertBook(
                PdfBookEntity(sha, "/tmp/x.pdf", "A PDF", null, 10, null, "[]", true, 1_000),
            )
        }
    }

    @After
    fun tearDown() {
        server.close()
        pdf.close()
        library.close()
    }

    // -- harness -----------------------------------------------------------

    private fun route(request: RecordedRequest): MockResponse {
        requests += request
        val path = request.url.encodedPath
        return when {
            path == "/v1/annotations/changes" -> {
                val since = request.url.queryParameter("since")?.toLongOrNull() ?: 0L
                val visible = JSONArray()
                feedItems.filter { it.optLong("seq") > since }.forEach { visible.put(it) }
                json(
                    JSONObject()
                        .put("annotations", visible)
                        .put("high_water", maxOf(since, seq))
                        .put("next_since", maxOf(since, seq))
                        .put("has_more", false)
                        .toString(),
                )
            }
            request.method == "POST" && path == "/v1/annotations" -> {
                pushQueue.removeFirstOrNull()?.let { json(it) } ?: run {
                    val item = JSONObject(request.body!!.utf8()).getJSONArray("annotations").getJSONObject(0)
                    val rev = item.optLong("base_rev", 0) + 1
                    json(
                        """{"results":[{"id":"${item.getString("id")}","status":"applied","rev":$rev,"seq":${++seq}}]}""",
                    )
                }
            }
            request.method == "DELETE" && path.startsWith("/v1/annotations/") -> {
                deleteQueue.removeFirstOrNull()?.let { json(it) }
                    ?: json("""{"id":"${path.removePrefix("/v1/annotations/")}","status":"applied","rev":2,"seq":${++seq}}""")
            }
            else -> MockResponse(code = 500, body = "unexpected ${request.method} ${request.target}")
        }
    }

    private fun json(body: String): MockResponse = MockResponse(code = 200, body = body)

    private fun baseUrl(): String = server.url("/").toString().trimEnd('/')

    private fun syncReport(bookUrl: String? = null): PdfAnnotationReport = runBlocking {
        PdfAnnotationSync(
            pdf = pdf,
            library = library,
            bookDao = library.bookDao(),
            identityDao = library.workIdentityDao(),
            deviceKey = { "device-a" },
            http = LiseurSyncHttp(),
            now = { clock },
        ).sync(baseUrl(), RemoteCredentials.Anonymous, peer, bookUrl)
    }

    private fun sync() {
        val report = syncReport()
        assertNull("sync reported a failure: ${report.failure?.message}", report.failure)
    }

    private fun pushBodies(): List<JSONObject> = requests
        .filter { it.method == "POST" && it.url.encodedPath == "/v1/annotations" }
        .map { JSONObject(it.body!!.utf8()).getJSONArray("annotations").getJSONObject(0) }

    private fun deletes(): List<RecordedRequest> = requests
        .filter { it.method == "DELETE" && it.url.encodedPath.startsWith("/v1/annotations/") }

    private fun rowId(annotation: PdfAnnotationEntity?) = annotation!!.id

    // -- tests -------------------------------------------------------------

    @Test
    fun aHighlightIsPushedWithAStableWireIdAndTitleCaseKind() = runBlocking {
        repository.saveHighlight(
            bookId = sha,
            page = 3,
            rects = listOf(floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f)),
            selectedText = "the passage",
            color = PdfAnnotationColors.YELLOW,
            now = 2_000,
        )
        sync()
        assertEquals(1, pushBodies().size)
        val item = pushBodies()[0]
        val id = item.getString("id")
        assertTrue("wire id too long: $id", id.toByteArray().size <= 64)
        assertEquals("pdf1-" + id.removePrefix("pdf1-").take(32), id)
        assertTrue(id.removePrefix("pdf1-").all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(0L, item.getLong("base_rev"))
        assertEquals(work, item.getString("work_id"))
        assertEquals(sha, item.getString("edition_sha"))
        assertEquals("highlight", item.getString("kind"))
        assertEquals("yellow", item.getString("color"))
        assertEquals("the passage", item.getString("excerpt"))
        val locator = item.getJSONObject("locator")
        assertEquals("liseur-pdf", locator.getString("format"))
        assertEquals(3, locator.getInt("page"))
        assertEquals(4, locator.getJSONArray("rects").getJSONArray(0).length())
        assertEquals(id, pdf.pdfDao().annotationByWireId(id)?.wireId)
    }

    @Test
    fun aSecondSyncWithNothingChangedDoesNotPushAgain() = runBlocking {
        repository.saveHighlight(sha, 1, emptyList(), "text", PdfAnnotationColors.YELLOW, 2_000)
        sync()
        val pushesAfterFirst = pushBodies().size
        assertEquals(1, pushesAfterFirst)
        sync()
        assertEquals(pushesAfterFirst, pushBodies().size)
    }

    @Test
    fun aPassageNoteIsSentAsAHighlightWithABody() = runBlocking {
        repository.saveNote(sha, 2, emptyList(), "text", "my note", PdfAnnotationColors.GREEN, 2_000)
        sync()
        val item = pushBodies()[0]
        assertEquals("highlight", item.getString("kind"))
        assertEquals("my note", item.getString("body"))
        assertEquals("green", item.getString("color"))
    }

    @Test
    fun aBookmarkIsPushedAsABookmarkWithPageAndOffset() = runBlocking {
        pdf.pdfDao().insertBookmark(
            PdfBookmarkEntity(bookId = sha, page = 5, offsetFraction = 0.25, title = "6", createdAt = 2_000),
        )
        sync()
        val item = pushBodies()[0]
        assertEquals("bookmark", item.getString("kind"))
        assertEquals("pdf1-" + item.getString("id").removePrefix("pdf1-"), item.getString("id"))
        val locator = item.getJSONObject("locator")
        assertEquals("liseur-pdf", locator.getString("format"))
        assertEquals(5, locator.getInt("page"))
        assertEquals(0.25, locator.getDouble("offset"), 1e-9)
        assertEquals("6", item.getString("excerpt"))
    }

    @Test
    fun theSixPaletteColoursRoundTrip() {
        val pairs = listOf(
            PdfAnnotationColors.YELLOW to "yellow",
            PdfAnnotationColors.GREEN to "green",
            PdfAnnotationColors.BLUE to "blue",
            PdfAnnotationColors.PINK to "pink",
            PdfAnnotationColors.PURPLE to "purple",
            PdfAnnotationColors.ORANGE to "orange",
        )
        for ((argb, token) in pairs) {
            assertEquals(token, PdfAnnotationColors.token(argb))
            assertEquals(argb, PdfAnnotationColors.argb(token))
        }
        assertEquals("yellow", PdfAnnotationColors.token(0))
    }

    @Test
    fun aRemoteHighlightAndBookmarkArePulledOnce() = runBlocking {
        feedItems += JSONObject(
            """{"id":"pdf1-otherdevice0000000000000000aaaa","rev":1,"seq":5,"work_id":"$work",
               "kind":"highlight","locator":{"format":"liseur-pdf","v":1,"page":4,"rects":[[0.1,0.2,0.3,0.4]]},
               "excerpt":"remote words","color":"purple","body":"remote note",
               "client_ts":"2027-01-01T00:00:00Z","updated_at":"2027-01-01T00:00:01Z"}""",
        )
        feedItems += JSONObject(
            """{"id":"pdf1-otherdevice0000000000000000bbbb","rev":1,"seq":6,"work_id":"$work",
               "kind":"bookmark","locator":{"format":"liseur-pdf","v":1,"page":7,"offset":0.5},
               "excerpt":"7","client_ts":"2027-01-01T00:00:00Z","updated_at":"2027-01-01T00:00:01Z"}""",
        )
        val first = syncReport()
        assertEquals(2, first.pulled)
        val note = pdf.pdfDao().annotationByWireId("pdf1-otherdevice0000000000000000aaaa")
        assertNotNull(note)
        assertEquals(4, note!!.page)
        assertEquals("remote note", note.note)
        assertEquals("NOTE", note.kind)
        assertEquals(PdfAnnotationColors.PURPLE, note.color)
        assertEquals("remote words", note.selectedText)
        val bookmark = pdf.pdfDao().bookmarkByWireId("pdf1-otherdevice0000000000000000bbbb")
        assertNotNull(bookmark)
        assertEquals(7, bookmark!!.page)
        assertEquals(0.5, bookmark.offsetFraction, 1e-9)

        val second = syncReport()
        assertEquals(0, second.pulled)
        assertEquals(1, pdf.pdfDao().allAnnotations(sha).size)
        assertEquals(1, pdf.pdfDao().allBookmarks(sha).size)
        assertEquals(0, pushBodies().size)
    }

    @Test
    fun aLocalEditIsPushedAgainstTheRevTheServerHolds() = runBlocking {
        val id = repository.saveHighlight(sha, 1, emptyList(), "text", PdfAnnotationColors.BLUE, 2_000)
        sync()
        val wire = pdf.pdfDao().annotation(id)!!.wireId!!
        clock = 3_000
        repository.updateNote(id, "edited", PdfAnnotationColors.BLUE)
        // updateNote stamps System.currentTimeMillis(); make sure it is newer than the ack.
        pdf.pdfDao().updateAnnotation(
            pdf.pdfDao().annotation(id)!!.copy(updatedAt = clock),
        )
        sync()
        val bodies = pushBodies()
        assertEquals(2, bodies.size)
        val edit = bodies[1]
        assertEquals(wire, edit.getString("id"))
        assertEquals(1L, edit.getLong("base_rev"))
        assertEquals("edited", edit.getString("body"))
        val state = pdf.pdfDao().syncState(peer, wire)
        assertEquals(2L, state!!.rev)
        assertNull(state.pendingJson)
    }

    @Test
    fun deletingTheLocalRowSendsRevNotBaseRev() = runBlocking {
        val id = repository.saveHighlight(sha, 1, emptyList(), "text", PdfAnnotationColors.YELLOW, 2_000)
        sync()
        val wire = pdf.pdfDao().annotation(id)!!.wireId!!
        repository.delete(id)
        sync()
        val deletes = deletes()
        assertEquals(1, deletes.size)
        val path = deletes[0].url.encodedPath
        assertEquals("/v1/annotations/$wire", path)
        assertEquals("1", deletes[0].url.queryParameter("rev"))
        assertNull("delete must not send base_rev", deletes[0].url.queryParameter("base_rev"))
        assertTrue(pdf.pdfDao().syncState(peer, wire)!!.deleted)
    }

    @Test
    fun aRemoteTombstoneRemovesTheLocalRow() = runBlocking {
        val id = repository.saveHighlight(sha, 1, emptyList(), "text", PdfAnnotationColors.YELLOW, 2_000)
        sync()
        val wire = pdf.pdfDao().annotation(id)!!.wireId!!
        feedItems += JSONObject(
            """{"id":"$wire","rev":2,"seq":${++seq},"work_id":"$work","deleted":true,"kind":"highlight"}""",
        )
        sync()
        assertNull(pdf.pdfDao().annotation(id))
        assertTrue(pdf.pdfDao().syncState(peer, wire)!!.deleted)
        assertEquals(0, deletes().size)
    }

    @Test
    fun aConflictAdoptsTheServerCopy() = runBlocking {
        val id = repository.saveHighlight(sha, 1, emptyList(), "text", PdfAnnotationColors.YELLOW, 2_000)
        sync()
        val wire = pdf.pdfDao().annotation(id)!!.wireId!!
        pdf.pdfDao().updateAnnotation(pdf.pdfDao().annotation(id)!!.copy(note = "mine", updatedAt = 3_000))
        pushQueue += """
            {"results":[{"id":"$wire","status":"conflict","reason":"rev conflict",
             "server":{"id":"$wire","rev":2,"seq":${++seq},"work_id":"$work","kind":"highlight",
               "locator":{"format":"liseur-pdf","v":1,"page":1,"rects":[]},
               "excerpt":"text","color":"yellow","body":"theirs",
               "client_ts":"2027-01-01T00:00:00Z","updated_at":"2027-01-01T00:00:02Z"}}]}
        """.trimIndent()
        sync()
        val row = pdf.pdfDao().annotation(id)!!
        assertEquals("theirs", row.note)
        val state = pdf.pdfDao().syncState(peer, wire)!!
        assertEquals(2L, state.rev)
        assertNull(state.pendingJson)
    }

    @Test
    fun anInvalidAnswerClearsPendingWithoutAnEndlessRetry() = runBlocking {
        repository.saveHighlight(sha, 1, emptyList(), "text", PdfAnnotationColors.YELLOW, 2_000)
        pushQueue += """{"results":[{"id":"x","status":"invalid","reason":"color off palette"}]}"""
        val first = syncReport()
        assertEquals(0, first.pushed)
        assertTrue(first.pending)
        val after = pushBodies().size
        sync()
        assertEquals(after, pushBodies().size)
    }

    @Test
    fun thePdfAnnotationPeerStateFollowsAnAccountRekeyAndIsForgottenOnDisconnect() = runBlocking {
        val dao = pdf.pdfDao()
        dao.upsertSyncState(PdfAnnotationSyncState("old", "pdf1-a", sha, work, "highlight", rev = 1, seq = 2, ackedAt = 3))
        dao.upsertCursor(PdfAnnotationCursor("old", 7))
        val store = PdfPeerSyncStore(pdf)

        assertTrue(store.accountOccupied("old"))
        assertTrue(store.rekeyAccount("old", "new"))
        assertFalse(store.accountOccupied("old"))
        assertTrue(store.accountOccupied("new"))
        assertNotNull(dao.syncState("new", "pdf1-a"))
        assertEquals(7, dao.cursor("new")!!.seq)
        // The destination already holds rows: nothing moves and the caller keeps the old key.
        dao.upsertCursor(PdfAnnotationCursor("busy", 1))
        assertFalse(store.rekeyAccount("new", "busy"))
        assertTrue(store.accountOccupied("new"))

        store.forgetAccount("new")
        assertFalse(store.accountOccupied("new"))
        assertNull(dao.cursor("new"))
    }

    @Test
    fun wireIdsDifferPerDeviceAndFitTheServerLimit() {
        val a = PdfWireId.forLocal("device-a", sha, "a", 1)
        val b = PdfWireId.forLocal("device-b", sha, "a", 1)
        assertTrue(a != b)
        assertEquals(a, PdfWireId.forLocal("device-a", sha, "a", 1))
        assertTrue(a.toByteArray().size <= 64)
        assertTrue(b.toByteArray().size <= 64)
    }

    @Test
    fun onlyPdfBooksBoundToTheAccountAreSynced() = runBlocking {
        repository.saveHighlight(sha, 1, emptyList(), "text", PdfAnnotationColors.YELLOW, 2_000)
        val report = runBlocking {
            PdfAnnotationSync(
                pdf = pdf,
                library = library,
                bookDao = library.bookDao(),
                identityDao = library.workIdentityDao(),
                deviceKey = { "device-a" },
                http = LiseurSyncHttp(),
                now = { clock },
            ).sync(baseUrl(), RemoteCredentials.Anonymous, "other-account")
        }
        assertEquals(0, report.pushed)
        assertEquals(0, pushBodies().size)
    }
}
