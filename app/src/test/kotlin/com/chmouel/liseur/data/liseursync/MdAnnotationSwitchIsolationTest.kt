package com.chmouel.liseur.data.liseursync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.db.AnnotationSync
import com.chmouel.liseur.data.db.BookAnnotation
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdSyncStore
import com.chmouel.liseur.data.markdown.MdWireId
import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.ServerKind
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * F2-2: the device's in-process disconnect → pair a clean account → first
 * automatic sync. The Markdown rows belong to the old account and must not
 * be pushed by the Markdown pass; and the EPUB annotation pass must ignore
 * the Markdown rows that earlier builds left in the main `annotations` table
 * (those were being pushed under every new account's token, polluting the
 * server and then landing back as duplicates).
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdAnnotationSwitchIsolationTest {

    private lateinit var h: MdAnnotationTestHarness

    @Before
    fun open() {
        CredentialCipher.keyForTesting =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val context = ApplicationProvider.getApplicationContext<Context>()
        h = MdAnnotationTestHarness(context)
        h.open()
    }

    @After
    fun close() {
        h.close()
        CredentialCipher.keyForTesting = null
    }

    private suspend fun gammaServer(): RemoteServer {
        val row = RemoteServer(
            kind = ServerKind.LISEUR_SYNC,
            baseUrl = h.baseUrl(),
            username = "gamma-app",
            passwordCipher = null,
            apiKeyCipher = null,
            accountId = null,
            userId = null,
            koboTokenCipher = null,
            canDownload = true,
            addedAt = h.clock,
            catalogSyncedAt = null,
            positionSyncedAt = null,
            syncToken = null,
            liseurTokenCipher = CredentialCipher.encrypt("gamma-secret"),
            liseurAccountId = "gamma-acc",
        )
        h.library.remoteServerDao().upsert(row)
        return row
    }

    private fun epubPass(now: Long) = LiseurSyncAnnotations(
        serverDao = h.library.remoteServerDao(),
        annotationDao = h.library.annotationDao(),
        syncDao = h.library.annotationSyncDao(),
        identityDao = h.library.workIdentityDao(),
        openableUrls = { listOf(MdShelfBridge.urlFor("b1")) },
        now = { now },
    )

    @Test
    fun `in-process switch first automatic sync sends no old account rows through either annotation pass`() = runBlocking {
        val a = h.account
        // Old account A owned the local Markdown marks.
        val noteA = h.seedNote(noteId = "n_alpha", selected = "alpha passage", tint = "YELLOW", ownerAccount = a)
        val bookmarkA = h.seedBookmark(
            bookmarkId = "b_alpha", anchor = "b:1:0.5", text = "alpha ribbon", ownerAccount = a,
            wireId = MdWireId.forBookmark(h.device, "b1", "c1", "b:1:0.5"),
        )
        val deletedId = "md1-alpha-deleted-bookmark"

        // Disconnect A: its Markdown sync state is gone, marks and owner stay.
        MdSyncStore(h.md).forgetAccount(a)
        h.library.annotationSyncDao().forgetPeer(a)
        assertEquals(0, h.md.annotationSync().countAccount(a))

        // Earlier builds had copied Markdown rows into the main annotations
        // table (book_id md:...), where the EPUB pass finds them. They stay
        // on disk, as on the device, and must now be ignored.
        val mdUrl = MdShelfBridge.urlFor("b1")
        val mdLocator = """{"type":"md","v":1,"path":"01-long.md","anchor":"r:1:2","chapter_fraction":0}"""
        h.library.annotationDao().upsert(
            BookAnnotation(
                id = noteA.wireId!!, bookId = mdUrl, kind = "NOTE", locatorJson = mdLocator,
                text = "alpha passage", note = "old alpha body", tint = "YELLOW", chapter = "One",
                createdAt = h.clock, updatedAt = h.clock * 1000,
            ),
        )
        h.library.annotationDao().upsert(
            BookAnnotation(
                id = bookmarkA.wireId!!, bookId = mdUrl, kind = "BOOKMARK", locatorJson = mdLocator,
                text = "alpha ribbon", chapter = "One", createdAt = h.clock, updatedAt = h.clock * 1000,
            ),
        )
        h.library.annotationDao().upsert(
            BookAnnotation(
                id = deletedId, bookId = mdUrl, kind = "BOOKMARK", locatorJson = mdLocator,
                text = "deleted ribbon", chapter = "One", createdAt = h.clock, updatedAt = h.clock * 1000,
            ),
        )

        // Pair the clean account gamma, switching the account key in-process.
        val server = gammaServer()
        val gamma = server.accountKey
        h.bind("b1", h.work, h.sha, peer = gamma)
        // A leftover pending EPUB write for a Markdown book under gamma (the
        // polluted state the old build produced) must not be replayed either.
        h.library.annotationSyncDao().upsert(
            AnnotationSync(
                id = noteA.wireId!!, peerId = gamma, bookId = mdUrl, workId = h.work,
                pendingKind = AnnotationSync.PENDING_WRITE,
                pendingJson = """{"id":"${noteA.wireId}","base_rev":0,"work_id":"${h.work}","kind":"highlight","locator":{},"client_ts":"2026-12-22T05:11:16.000000Z"}""",
                pendingRev = 0,
                pendingFingerprint = "pending-fp",
            ),
        )

        // First automatic sync right after connect: the position/annotation
        // runner against the fresh account (empty server).
        h.queue.addLast(h.json("""{"ops":[],"furthest":[],"furthest_floors":{},"snapshot_seq":0}"""))
        h.queue.addLast(h.json("""{"ops":[],"high_water":0,"has_more":false,"furthest_floors":{}}"""))
        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":0}"""))
        h.liveSetQueue.addLast(h.json(h.liveBody()))
        h.feedQueue.addLast(h.json(h.changesBody(emptyList(), highWater = 0, nextSince = 0)))
        val pass = h.runner().sync(
            h.baseUrl(), RemoteCredentials.Bearer("gamma-secret"), gamma, serverDeviceId = null,
        )
        assertEquals(0, pass.annotationsPushed)

        // The EPUB annotation pass of the same automatic run (ADR-0028)
        // runs right after the Markdown stage in production.
        val peer = LiseurSyncAnnotations.Peer(
            baseUrl = h.baseUrl(),
            credentials = RemoteCredentials.Bearer("gamma-secret"),
            peerId = gamma,
            accountKey = gamma,
            cursorSeq = 0L,
        )
        val epubOutcome = epubPass(h.clock).sync(peer, book = null)
        assertEquals(0, epubOutcome.pushed)

        // No push, no delete of any old account row under gamma's token.
        assertTrue("gamma server must receive no annotation POST", h.pushBodies().isEmpty())
        assertTrue("gamma server must receive no annotation DELETE", h.deleteRequests().isEmpty())
        for (request in h.snapshot()) {
            val body = request.body?.utf8().orEmpty()
            assertTrue("request body carried old alpha wire id", !body.contains(noteA.wireId!!))
            assertTrue("request body carried old alpha bookmark", !body.contains(bookmarkA.wireId!!))
            assertTrue("request body carried the deleted bookmark", !body.contains(deletedId))
        }

        // Gamma owns nothing locally yet; A's rows are intact under A.
        assertEquals(a, h.md.notes().get(noteA.noteId)!!.ownerAccount)
        assertEquals(a, h.md.bookmarks().get(bookmarkA.bookmarkId)!!.ownerAccount)
        assertTrue(h.md.notes().listVisible("b1", gamma).isEmpty())
        assertTrue(h.md.bookmarks().listVisible("b1", gamma).isEmpty())
        assertTrue("no markdown sync rows for gamma", h.md.annotationSync().syncFor(gamma).isEmpty())
        assertNotNull("gamma's own cursor was built", h.md.annotationSync().cursor(gamma))

        // The EPUB pass left the main annotations table and sync state alone:
        // nothing pushed, nothing new landed, pending row untouched.
        assertEquals(3, h.library.annotationDao().all().size)
        assertNull(h.library.annotationDao().byId("gamma-landed-mark"))
        assertEquals(0, h.library.annotationSyncDao().forPeer(gamma).count { it.id !in setOf(noteA.wireId, bookmarkA.wireId, deletedId) })
    }

    @Test
    fun `after a force-stop restart neither annotation pass pushes or pulls old markdown rows`() = runBlocking {
        val a = h.account
        val noteA = h.seedNote(noteId = "n_alpha", selected = "alpha passage", tint = "YELLOW", ownerAccount = a)
        MdSyncStore(h.md).forgetAccount(a)
        h.library.annotationSyncDao().forgetPeer(a)
        val mdUrl = MdShelfBridge.urlFor("b1")
        val mdLocator = """{"type":"md","v":1,"path":"01-long.md","anchor":"r:1:2","chapter_fraction":0}"""
        h.library.annotationDao().upsert(
            BookAnnotation(
                id = noteA.wireId!!, bookId = mdUrl, kind = "NOTE", locatorJson = mdLocator,
                text = "alpha passage", note = "old alpha body", tint = "YELLOW", chapter = "One",
                createdAt = h.clock, updatedAt = h.clock * 1000,
            ),
        )
        val server = gammaServer()
        val gamma = server.accountKey
        h.bind("b1", h.work, h.sha, peer = gamma)

        // First clean run builds gamma's own cursor (fresh runner instance).
        h.queue.addLast(h.json("""{"ops":[],"furthest":[],"furthest_floors":{},"snapshot_seq":0}"""))
        h.queue.addLast(h.json("""{"ops":[],"high_water":0,"has_more":false,"furthest_floors":{}}"""))
        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":0}"""))
        h.liveSetQueue.addLast(h.json(h.liveBody()))
        h.feedQueue.addLast(h.json(h.changesBody(emptyList(), highWater = 0, nextSince = 0)))
        h.runner().sync(h.baseUrl(), RemoteCredentials.Bearer("gamma-secret"), gamma, serverDeviceId = null)

        // Force-stop: every object is rebuilt on the same database files.
        val restartedRunner = h.runner()
        val restartedEpub = epubPass(h.clock)
        val peer = LiseurSyncAnnotations.Peer(
            baseUrl = h.baseUrl(),
            credentials = RemoteCredentials.Bearer("gamma-secret"),
            peerId = gamma,
            accountKey = gamma,
            cursorSeq = 0L,
        )
        assertTrue(h.pushBodies().isEmpty())
        assertTrue(h.deleteRequests().isEmpty())
        val before = h.snapshot().size

        // The EPUB pass of the restarted process does nothing at all.
        restartedEpub.sync(peer, book = null)
        assertEquals("restarted EPUB pass must not talk to the server about Markdown books", before, h.snapshot().size)

        // The Markdown pass of the restarted process pulls its empty feed and pushes nothing.
        h.queue.addLast(h.json("""{"ops":[],"furthest":[],"furthest_floors":{},"snapshot_seq":0}"""))
        h.queue.addLast(h.json("""{"ops":[],"high_water":0,"has_more":false,"furthest_floors":{}}"""))
        h.feedQueue.addLast(h.json("""{"annotations":[],"high_water":0}"""))
        h.liveSetQueue.addLast(h.json(h.liveBody()))
        h.feedQueue.addLast(h.json(h.changesBody(emptyList(), highWater = 0, nextSince = 0)))
        val pass = restartedRunner.sync(
            h.baseUrl(), RemoteCredentials.Bearer("gamma-secret"), gamma, serverDeviceId = null,
        )
        assertEquals(0, pass.annotationsPushed)
        assertTrue(h.pushBodies().isEmpty())
        assertTrue(h.deleteRequests().isEmpty())
        assertTrue(h.md.notes().listVisible("b1", gamma).isEmpty())
        assertTrue(h.md.bookmarks().listVisible("b1", gamma).isEmpty())
        assertEquals(a, h.md.notes().get(noteA.noteId)!!.ownerAccount)
        assertEquals("only alpha's own note remains in the main annotations table", 1, h.library.annotationDao().all().size)
        assertNull("no gamma-owned duplicate landed", h.md.notes().listVisible("b1", gamma).firstOrNull())
    }
}
