package com.chmouel.liseur.data.liseursync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.WorkAlias
import com.chmouel.liseur.data.markdown.MdBundle
import com.chmouel.liseur.data.markdown.MdBundleExporter
import com.chmouel.liseur.data.markdown.MdImporter
import com.chmouel.liseur.data.markdown.MdAnnotationSync as SyncRow
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdWireId
import com.chmouel.liseur.data.remote.AccountWriteGate
import com.chmouel.liseur.data.remote.RemoteCredentials
import java.io.File
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The outbound half of Markdown annotation sync: exact bytes kept before a
 * send, replays after a lost answer, edits made while a write is in flight,
 * conflicts against the sent version, deletes (success, 404, 409, dot ids,
 * never-uploaded) and live-set absence.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdAnnotationSyncTest {

    private lateinit var h: MdAnnotationTestHarness

    @Before
    fun open() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        h = MdAnnotationTestHarness(context)
        h.open()
    }

    @After
    fun close() {
        h.close()
    }

    @Test
    fun `a work alias naming another edition is not a binding`() = runBlocking {
        h.library.workIdentityDao().upsert(
            WorkAlias(
                bookUrl = MdShelfBridge.urlFor(h.bookId),
                peerId = h.account,
                workId = h.work,
                confidence = WorkAlias.HIGH,
                editionSha = "another-edition",
                resolvedAt = 1,
            ),
        )

        val bindings = mdWorkBindings(
            h.library.bookDao(), h.library.workIdentityDao(), h.account, null,
        )

        assertTrue(bindings.isEmpty())
    }

    private fun itemOf(note: com.chmouel.liseur.data.markdown.MdNote, baseRev: Long = 0) =
        MdAnnotationWire.item(note, h.work, h.sha, baseRev, 0, 2, h.device)!!

    @Test
    fun `a pending write is stored byte for byte before sending and replayed unchanged`() = runBlocking {
        h.seedCursor()
        h.repo().saveHighlight("b1", "c1", "One", "the passage", "YELLOW", "r:1:2")
        val note = h.md.notes().list("b1").single()
        val expected = itemOf(note)

        var captured: String? = null
        var rowWhileInFlight: SyncRow? = null
        h.beforePush = { request ->
            val body = request.body!!.utf8()
            captured = body
            rowWhileInFlight = runBlocking { h.md.annotationSync().syncFor(h.account).single() }
            val row = rowWhileInFlight!!
            assertEquals(body, MdAnnotationWire.batchBodyOf(listOf(row.pendingJson!!)))
        }
        // The answer never reaches the server's accept path: nothing settled.
        h.queue.addLast(MockResponse(code = 500, body = ""))
        val first = h.sync()

        assertEquals(0, first.pushed)
        val inFlight = rowWhileInFlight!!
        assertEquals(SyncRow.PENDING_WRITE, inFlight.pendingKind)
        assertEquals(expected.json, inFlight.pendingJson)
        assertEquals(expected.fingerprint, inFlight.pendingFingerprint)
        assertEquals(0L, inFlight.pendingRev)
        assertEquals(MdAnnotationWire.batchBodyOf(listOf(expected.json)), captured)
        val kept = h.md.annotationSync().syncRow(h.account, expected.id)!!
        assertEquals(SyncRow.PENDING_WRITE, kept.pendingKind)
        assertEquals(expected.json, kept.pendingJson)

        // Next round: settle replays the stored bytes and lands the answer.
        h.beforePush = null
        h.queue.addLast(h.applied(expected.id, rev = 1, seq = 5))
        val second = h.sync()
        assertEquals(1, second.pushed)
        val bodies = h.pushBodies()
        assertEquals(2, bodies.size)
        assertEquals("byte-for-byte replay", bodies[0], bodies[1])
        val settled = h.md.annotationSync().syncRow(h.account, expected.id)!!
        assertEquals(1L, settled.rev)
        assertEquals(5L, settled.seq)
        assertNull(settled.pendingKind)
        assertNull(settled.pendingJson)
        assertEquals(expected.fingerprint, settled.ackedFingerprint)
        assertEquals(1, h.md.notes().list("b1").size)

        // Nothing changed locally: a third round sends no write at all.
        h.sync()
        assertEquals(2, h.pushBodies().size)
        assertEquals(1, h.md.notes().list("b1").size)
    }

    @Test
    fun `a replay answered duplicate lands the same rev seq and acked then stops`() = runBlocking {
        h.seedCursor()
        val note = h.seedNote(noteId = "h_dup", tint = "YELLOW")
        val expected = itemOf(note)
        // The server applied rev 1 / seq 7 on the first attempt, whose answer was lost.
        h.seedSyncRow(
            wireId = expected.id,
            rev = 0,
            seq = 0,
            acked = null,
            pendingKind = SyncRow.PENDING_WRITE,
            pendingJson = expected.json,
            pendingRev = 0,
            pendingFingerprint = expected.fingerprint,
        )
        h.queue.addLast(h.duplicate(expected.id, rev = 1, seq = 7))
        val report = h.sync()

        assertEquals(1, report.pushed)
        val row = h.md.annotationSync().syncRow(h.account, expected.id)!!
        assertEquals(1L, row.rev)
        assertEquals(7L, row.seq)
        assertNull(row.pendingKind)
        assertEquals(expected.fingerprint, row.ackedFingerprint)
        assertEquals(1, h.md.notes().list("b1").size)
        assertEquals(1, h.pushBodies().size)

        h.sync()
        assertEquals("an acknowledged mark is not sent again", 1, h.pushBodies().size)
    }

    @Test
    fun `an edit made while the write is in flight stays dirty and goes next at the new base rev`() = runBlocking {
        h.seedCursor()
        h.repo().saveHighlight("b1", "c1", "One", "the passage", "YELLOW", "r:1:2")
        val original = h.md.notes().list("b1").single()
        val sent = itemOf(original)
        var edited = false
        h.beforePush = { _ ->
            if (!edited) {
                edited = true
                runBlocking {
                    h.clock += 1_000
                    h.repo().recolour(h.md.notes().byWireId(sent.id)!!, "BLUE")
                }
            }
        }
        h.queue.addLast(h.applied(sent.id, rev = 1, seq = 5))
        val first = h.sync()
        assertEquals(1, first.pushed)

        val rowAfterAck = h.md.annotationSync().syncRow(h.account, sent.id)!!
        assertEquals(1L, rowAfterAck.rev)
        assertNull(rowAfterAck.pendingKind)
        assertEquals("acked is the sent version", sent.fingerprint, rowAfterAck.ackedFingerprint)
        val editedLocal = h.md.notes().byWireId(sent.id)!!
        assertEquals("BLUE", editedLocal.tint)
        assertNotEquals(rowAfterAck.ackedFingerprint, h.fp(editedLocal))

        h.beforePush = null
        h.queue.addLast(h.applied(sent.id, rev = 2, seq = 8))
        val second = h.sync()
        assertEquals(1, second.pushed)
        val bodies = h.pushBodies()
        assertEquals(2, bodies.size)
        val secondSent = JSONObject(bodies[1]).getJSONArray("annotations").getJSONObject(0)
        assertEquals(sent.id, secondSent.getString("id"))
        assertEquals(1L, secondSent.getLong("base_rev"))
        assertEquals("blue", secondSent.getString("color"))
        val finalRow = h.md.annotationSync().syncRow(h.account, sent.id)!!
        assertEquals(2L, finalRow.rev)
        assertEquals(8L, finalRow.seq)
        assertNull(finalRow.pendingKind)
        assertEquals(h.fp(h.md.notes().byWireId(sent.id)!!), finalRow.ackedFingerprint)
        assertEquals("one wire id, still one row", 1, h.md.notes().list("b1").size)
    }

    @Test
    fun `a conflict replaces a local row not edited since the send with the server copy`() = runBlocking {
        h.seedCursor()
        val seeded = h.confirmedHighlight(tint = "YELLOW")
        val wire = seeded.wireId!!
        h.clock += 1_000
        h.repo().recolour(h.md.notes().byWireId(wire)!!, "GREEN")
        val serverTs = "2026-12-21T10:00:00.250000Z"
        val server = h.recordJson(id = wire, rev = 2, seq = 9, color = "pink", clientTs = serverTs)
        h.queue.addLast(
            h.pushResults("""{"id":"$wire","status":"conflict","rev":2,"seq":9,"server":$server}"""),
        )
        val report = h.sync()

        assertEquals(1, report.pushed)
        val local = h.md.notes().byWireId(wire)!!
        assertEquals("PINK", local.tint)
        assertEquals(MdAnnotationWire.micros(serverTs) / 1000L, local.updatedAt)
        val row = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(2L, row.rev)
        assertEquals(9L, row.seq)
        assertNull(row.pendingKind)
        assertNull(row.pendingJson)
        assertEquals(h.fp(local), row.ackedFingerprint)
        assertEquals(h.serverCopyFingerprint(server, existing = seeded), row.ackedFingerprint)

        h.sync()
        assertEquals("nothing left to push after server-wins", 1, h.pushBodies().size)
        assertEquals(1, h.md.notes().list("b1").size)
    }

    @Test
    fun `a conflict keeps an edit made after the send and pushes it next at the server rev`() = runBlocking {
        h.seedCursor()
        val seeded = h.confirmedHighlight(tint = "YELLOW")
        val wire = seeded.wireId!!
        h.clock += 1_000
        h.repo().recolour(h.md.notes().byWireId(wire)!!, "GREEN")
        var edited = false
        h.beforePush = { _ ->
            if (!edited) {
                edited = true
                runBlocking {
                    h.clock += 1_000
                    h.repo().recolour(h.md.notes().byWireId(wire)!!, "BLUE")
                }
            }
        }
        val serverTs = "2026-12-21T10:00:00.250000Z"
        val server = h.recordJson(id = wire, rev = 2, seq = 9, color = "pink", clientTs = serverTs)
        h.queue.addLast(
            h.pushResults("""{"id":"$wire","status":"conflict","rev":2,"seq":9,"server":$server}"""),
        )
        val first = h.sync()
        assertEquals(1, first.pushed)

        val kept = h.md.notes().byWireId(wire)!!
        assertEquals("BLUE", kept.tint)
        val row = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(2L, row.rev)
        assertEquals(9L, row.seq)
        assertNull(row.pendingKind)
        assertEquals(h.serverCopyFingerprint(server, existing = null), row.ackedFingerprint)
        assertNotEquals("the later edit is still owed", row.ackedFingerprint, h.fp(kept))

        h.beforePush = null
        h.queue.addLast(h.applied(wire, rev = 3, seq = 12))
        val second = h.sync()
        assertEquals(1, second.pushed)
        val sent = JSONObject(h.pushBodies().last()).getJSONArray("annotations").getJSONObject(0)
        assertEquals(wire, sent.getString("id"))
        assertEquals(2L, sent.getLong("base_rev"))
        assertEquals("blue", sent.getString("color"))
        val finalRow = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(3L, finalRow.rev)
        assertEquals(12L, finalRow.seq)
        assertEquals(h.fp(h.md.notes().byWireId(wire)!!), finalRow.ackedFingerprint)
        assertEquals("BLUE", h.md.notes().byWireId(wire)!!.tint)
    }

    @Test
    fun `a deleted mark whose DELETE meets a newer server rev comes back as the server version`() = runBlocking {
        h.seedCursor()
        val seeded = h.confirmedHighlight(tint = "YELLOW")
        val wire = seeded.wireId!!
        h.repo().deleteNote(seeded.noteId)
        assertNull(h.md.notes().byWireId(wire))

        var rowWhileDeleting: SyncRow? = null
        var localWhileDeleting: com.chmouel.liseur.data.markdown.MdNote? = null
        h.beforeDelete = { _ ->
            runBlocking {
                rowWhileDeleting = h.md.annotationSync().syncRow(h.account, wire)
                localWhileDeleting = h.md.notes().byWireId(wire)
            }
        }
        val serverTs = "2026-12-21T11:00:00.000000Z"
        val server = h.recordJson(id = wire, rev = 2, seq = 9, color = "pink", clientTs = serverTs)
        h.queue.addLast(MockResponse(code = 409, body = """{"error":"rev conflict","server":$server}"""))
        h.sync()

        assertEquals(SyncRow.PENDING_DELETE, rowWhileDeleting!!.pendingKind)
        assertEquals(1L, rowWhileDeleting!!.pendingRev)
        assertNull(localWhileDeleting)
        val deletes = h.deleteRequests()
        assertEquals(1, deletes.size)
        assertEquals("DELETE", deletes[0].method)
        assertEquals("/v1/annotations/$wire", deletes[0].url.encodedPath)
        assertEquals("1", deletes[0].url.queryParameter("rev"))

        val restored = h.md.notes().byWireId(wire)
        assertNotNull(restored)
        assertEquals(wire, restored!!.noteId)
        assertEquals("PINK", restored.tint)
        val row = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(2L, row.rev)
        assertEquals(9L, row.seq)
        assertNull(row.pendingKind)
        assertEquals(h.fp(restored), row.ackedFingerprint)
        assertEquals("restored, not duplicated", 1, h.md.notes().list("b1").size)

        h.beforeDelete = null
        h.sync()
        assertEquals("no second delete", 1, h.deleteRequests().size)
    }

    @Test
    fun `a delete answered applied or duplicate removes the sync row`() = runBlocking {
        h.seedCursor()
        val one = h.confirmedHighlight(noteId = "h_one", anchor = "r:1:2")
        h.repo().deleteNote(one.noteId)
        h.queue.addLast(h.deleteApplied(one.wireId!!, rev = 2, seq = 9))
        h.sync()
        assertEquals(1, h.deleteRequests().size)
        assertNull(h.md.annotationSync().syncRow(h.account, one.wireId!!))
        assertTrue(h.md.notes().list("b1").isEmpty())

        // A repeat delete (the server already holds the tombstone) is a success too.
        val two = h.confirmedHighlight(noteId = "h_two", anchor = "r:2:3", seq = 6)
        h.repo().deleteNote(two.noteId)
        h.queue.addLast(h.deleteApplied(two.wireId!!, rev = 2, seq = 10, status = "duplicate"))
        h.sync()
        assertEquals(2, h.deleteRequests().size)
        assertNull(h.md.annotationSync().syncRow(h.account, two.wireId!!))
        assertTrue(h.md.notes().list("b1").isEmpty())
    }

    @Test
    fun `a delete answered not found removes the sync row quietly`() = runBlocking {
        h.seedCursor()
        val seeded = h.confirmedHighlight()
        val wire = seeded.wireId!!
        h.repo().deleteNote(seeded.noteId)
        h.queue.addLast(MockResponse(code = 404, body = """{"error":"annotation not found"}"""))
        h.sync()

        assertEquals(1, h.deleteRequests().size)
        assertNull(h.md.annotationSync().syncRow(h.account, wire))
        assertTrue(h.md.notes().list("b1").isEmpty())
    }

    @Test
    fun `a deletion the server never confirmed sends nothing`() = runBlocking {
        h.seedCursor()
        // Created and removed before any round: no sync row exists at all.
        h.repo().saveHighlight("b1", "c1", "One", "the passage", "YELLOW", "r:1:2")
        h.repo().deleteNote(h.md.notes().list("b1").single().noteId)
        h.sync()
        assertTrue(h.deleteRequests().isEmpty())
        assertTrue(h.pushBodies().isEmpty())
        assertTrue(h.md.annotationSync().syncFor(h.account).isEmpty())

        // A row that exists but was never confirmed (rev 0) is dropped locally.
        val seeded = h.seedNote(noteId = "h_never_sent", anchor = "r:2:3")
        h.seedSyncRow(wireId = seeded.wireId!!, rev = 0, seq = 0, acked = null)
        h.repo().deleteNote(seeded.noteId)
        h.sync()
        assertNull(h.md.annotationSync().syncRow(h.account, seeded.wireId!!))
        assertTrue(h.deleteRequests().isEmpty())
        assertTrue(h.pushBodies().isEmpty())
    }

    @Test
    fun `a wire id that is a dot segment is never sent for deletion`() = runBlocking {
        h.seedCursor()
        val one = h.seedNote(noteId = "h_dot", anchor = "r:1:2", wireId = ".")
        val two = h.seedNote(noteId = "h_dotdot", anchor = "r:2:3", wireId = "..")
        h.seedSyncRow(wireId = ".", rev = 1, seq = 5, acked = h.fp(one))
        h.seedSyncRow(wireId = "..", rev = 1, seq = 6, acked = h.fp(two))
        h.repo().deleteNote(one.noteId)
        h.repo().deleteNote(two.noteId)
        h.sync()

        assertTrue(h.deleteRequests().isEmpty())
        for (id in listOf(".", "..")) {
            val row = h.md.annotationSync().syncRow(h.account, id)
            assertNotNull("the agreement stays for $id", row)
            assertNull("never marked pending for $id", row!!.pendingKind)
            assertEquals(1L, row.rev)
        }
        assertTrue(h.md.notes().list("b1").isEmpty())
    }

    @Test
    fun `a delete rebuilt while in flight keeps the tombstone rev for a deliberate revival`() = runBlocking {
        h.seedCursor()
        val seeded = h.confirmedHighlight()
        val wire = seeded.wireId!!
        h.repo().deleteNote(seeded.noteId)
        var rebuilt = false
        h.beforeDelete = { _ ->
            if (!rebuilt) {
                rebuilt = true
                runBlocking {
                    // A backup restores the same mark while the delete is in the air.
                    h.seedNote(noteId = seeded.noteId, anchor = seeded.anchor, selected = seeded.selectedText ?: "the passage", tint = "BLUE", updatedAt = h.clock + 5_000)
                    h.md.notes().upsert(h.md.notes().get(seeded.noteId)!!.copy(wireId = wire))
                }
            }
        }
        h.queue.addLast(h.deleteApplied(wire, rev = 2, seq = 9))
        h.sync()

        val rebuiltNote = h.md.notes().byWireId(wire)
        assertNotNull(rebuiltNote)
        assertEquals("BLUE", rebuiltNote!!.tint)
        val row = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(2L, row.rev)
        assertEquals(9L, row.seq)
        assertNull(row.pendingKind)
        assertNull(row.ackedFingerprint)
        assertEquals(1, h.deleteRequests().size)

        // Next round offers the rebuilt mark at the tombstone rev as a revival.
        h.beforeDelete = null
        h.queue.addLast(h.applied(wire, rev = 3, seq = 12))
        val second = h.sync()
        assertEquals(1, second.pushed)
        val sent = JSONObject(h.pushBodies().last()).getJSONArray("annotations").getJSONObject(0)
        assertEquals(2L, sent.getLong("base_rev"))
        assertEquals("blue", sent.getString("color"))
        val finalRow = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(3L, finalRow.rev)
        assertEquals(h.fp(h.md.notes().byWireId(wire)!!), finalRow.ackedFingerprint)
    }

    @Test
    fun `an acknowledged mark missing from the live set is removed without a request`() = runBlocking {
        h.seedCursor(workReconciledAt = h.clock - 8 * MdAnnotationTestHarness.DAY_MS)
        val seeded = h.confirmedHighlight()
        h.liveSetQueue.addLast(h.json(h.liveBody()))
        h.sync()

        assertTrue("the local mark is gone", h.md.notes().list("b1").isEmpty())
        assertNull(h.md.annotationSync().syncRow(h.account, seeded.wireId!!))
        assertTrue("no push for a swept mark", h.pushBodies().isEmpty())
        assertTrue("no delete for a swept mark", h.deleteRequests().isEmpty())
        assertEquals(1, h.liveSetRequests().size)
    }

    @Test
    fun `an edit arriving during the live set fetch is neither swept nor pushed unseen`() = runBlocking {
        h.seedCursor(workReconciledAt = h.clock - 8 * MdAnnotationTestHarness.DAY_MS)
        val seeded = h.confirmedHighlight()
        val wire = seeded.wireId!!
        var edited = false
        h.beforeLiveSet = { _ ->
            if (!edited) {
                edited = true
                runBlocking {
                    h.clock += 1_000
                    h.repo().recolour(h.md.notes().byWireId(wire)!!, "BLUE")
                }
            }
        }
        h.liveSetQueue.addLast(h.json(h.liveBody()))
        h.sync()

        val kept = h.md.notes().byWireId(wire)
        assertNotNull("changed while the live set was in flight", kept)
        assertEquals("BLUE", kept!!.tint)
        val row = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(1L, row.rev)
        assertNull(row.pendingKind)
        assertTrue("the id was not seen live, so not offered", h.pushBodies().isEmpty())
        assertTrue(h.deleteRequests().isEmpty())
    }

    @Test
    fun `a create meeting a tombstone is removed locally when not edited after sending`() = runBlocking {
        h.seedCursor()
        h.repo().saveHighlight("b1", "c1", "One", "the passage", "YELLOW", "r:1:2")
        val wire = h.md.notes().list("b1").single().wireId!!
        val tomb = h.tombstoneJson(wire, rev = 3, seq = 9)
        h.queue.addLast(
            h.pushResults("""{"id":"$wire","status":"conflict","rev":3,"seq":9,"server":$tomb}"""),
        )
        h.sync()

        assertNull(h.md.notes().byWireId(wire))
        assertNull(h.md.annotationSync().syncRow(h.account, wire))
        assertTrue(h.md.notes().list("b1").isEmpty())
    }

    @Test
    fun `a create edited after sending survives a tombstone at the tombstone rev`() = runBlocking {
        h.seedCursor()
        h.repo().saveHighlight("b1", "c1", "One", "the passage", "YELLOW", "r:1:2")
        val wire = h.md.notes().list("b1").single().wireId!!
        var edited = false
        h.beforePush = { _ ->
            if (!edited) {
                edited = true
                runBlocking {
                    h.clock += 1_000
                    h.repo().recolour(h.md.notes().byWireId(wire)!!, "BLUE")
                }
            }
        }
        val tomb = h.tombstoneJson(wire, rev = 3, seq = 9)
        h.queue.addLast(
            h.pushResults("""{"id":"$wire","status":"conflict","rev":3,"seq":9,"server":$tomb}"""),
        )
        h.sync()

        val kept = h.md.notes().byWireId(wire)
        assertNotNull("the newer edit stays", kept)
        assertEquals("BLUE", kept!!.tint)
        val row = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(3L, row.rev)
        assertEquals(9L, row.seq)
        assertNull(row.ackedFingerprint)
        assertNull(row.pendingKind)

        h.beforePush = null
        h.queue.addLast(h.applied(wire, rev = 4, seq = 12))
        val second = h.sync()
        assertEquals(1, second.pushed)
        val sent = JSONObject(h.pushBodies().last()).getJSONArray("annotations").getJSONObject(0)
        assertEquals(3L, sent.getLong("base_rev"))
        assertEquals("blue", sent.getString("color"))
        val finalRow = h.md.annotationSync().syncRow(h.account, wire)!!
        assertEquals(4L, finalRow.rev)
        assertEquals(h.fp(h.md.notes().byWireId(wire)!!), finalRow.ackedFingerprint)
    }

    @Test
    fun `one hundred fifty marks go out as one hundred then fifty`() = runBlocking {
        h.seedCursor()
        for (i in 0 until 150) {
            h.seedNote(noteId = "h_$i", anchor = "r:$i:1", selected = "passage $i", wireId = MdWireId.forNote(h.device, "h_$i"))
        }
        h.pushResponder = h.autoApplied(rev = 1)
        val report = h.sync()

        assertEquals(150, report.pushed)
        val bodies = h.pushBodies()
        assertEquals(2, bodies.size)
        assertEquals(100, JSONObject(bodies[0]).getJSONArray("annotations").length())
        assertEquals(50, JSONObject(bodies[1]).getJSONArray("annotations").length())
        val rows = h.md.annotationSync().syncFor(h.account)
        assertEquals(150, rows.size)
        assertTrue(rows.all { it.rev == 1L && it.pendingKind == null && it.ackedFingerprint != null })
    }

    @Test
    fun `a refused batch is halved to single items and a bad item stays rejected until edited`() = runBlocking {
        h.seedCursor()
        val notes = listOf("good-a", "good-b", "bad", "good-d")
        for (name in notes) {
            h.seedNote(noteId = "h_$name", anchor = "r:${name.length}:2", selected = name, wireId = MdWireId.forNote(h.device, "h_$name"))
        }
        val badNote = h.md.notes().byWireId(MdWireId.forNote(h.device, "h_bad"))!!
        val badWire = badNote.wireId!!
        val badFingerprint = itemOf(badNote).fingerprint
        h.pushResponder = { array ->
            if (array.length() > 1) {
                MockResponse(code = 400, body = """{"error":"batch too large"}""")
            } else {
                val only = array.getJSONObject(0)
                if (only.getString("excerpt") == "bad") {
                    MockResponse(code = 400, body = """{"error":"invalid"}""")
                } else {
                    h.json("""{"results":[{"id":${JSONObject.quote(only.getString("id"))},"status":"applied","rev":1,"seq":${h.pushCounter++}}]}""")
                }
            }
        }
        val report = h.sync()

        assertEquals(3, report.pushed)
        val bodies = h.pushBodies()
        assertEquals(listOf(4, 2, 1, 1, 2, 1, 1), bodies.map { JSONObject(it).getJSONArray("annotations").length() })
        val badRow = h.md.annotationSync().syncRow(h.account, badWire)!!
        assertNull(badRow.pendingKind)
        assertNull(badRow.pendingJson)
        assertEquals(0L, badRow.rev)
        assertEquals(badFingerprint, badRow.rejectedFingerprint)
        val goodRows = h.md.annotationSync().syncFor(h.account).filter { it.wireId != badWire }
        assertEquals(3, goodRows.size)
        assertTrue(goodRows.all { it.rev == 1L && it.rejectedFingerprint == null && it.ackedFingerprint != null })

        // Unchanged content is not offered again.
        h.pushResponder = h.autoApplied(rev = 1)
        h.sync()
        assertEquals(7, h.pushBodies().size)

        // A local edit changes the fingerprint and it goes out again.
        h.clock += 1_000
        h.repo().recolour(h.md.notes().byWireId(badWire)!!, "PINK")
        h.sync()
        val bodiesAfter = h.pushBodies()
        assertEquals(8, bodiesAfter.size)
        val sent = JSONObject(bodiesAfter.last()).getJSONArray("annotations").getJSONObject(0)
        assertEquals(badWire, sent.getString("id"))
        assertEquals("pink", sent.getString("color"))
        val finalRow = h.md.annotationSync().syncRow(h.account, badWire)!!
        assertEquals(1L, finalRow.rev)
        assertNull(finalRow.rejectedFingerprint)
        assertEquals(h.fp(h.md.notes().byWireId(badWire)!!), finalRow.ackedFingerprint)
    }

    @Test
    fun `invalid refusals are sorted into defer rename and reject`() = runBlocking {
        h.seedCursor()
        val cases = linkedMapOf(
            "cap" to "annotation cap reached for this work",
            "future" to "client_ts in the future",
            "work" to "unknown work",
            "edition" to "unknown edition for this work",
            "body" to "body too large",
            "weird" to "some brand new refusal",
        )
        val wires = linkedMapOf<String, String>()
        for ((name, _) in cases) {
            val note = h.seedNote(noteId = "h_$name", anchor = "r:${name.length}:3", selected = name, wireId = MdWireId.forNote(h.device, "h_$name"))
            wires[name] = note.wireId!!
        }
        val reasonsById = cases.entries.associate { (name, reason) -> wires[name]!! to reason }
        val fingerprints = wires.entries.associate { (name, wire) -> wire to itemOf(h.md.notes().byWireId(wire)!!).fingerprint }
        h.pushResponder = { array ->
            val entries = (0 until array.length()).joinToString(",") { index ->
                val id = array.getJSONObject(index).getString("id")
                val reason = reasonsById[id] ?: "unexpected"
                """{"id":${JSONObject.quote(id)},"status":"invalid","reason":${JSONObject.quote(reason)}}"""
            }
            h.json("""{"results":[$entries]}""")
        }
        val report = h.sync()
        assertEquals(0, report.pushed)

        for (name in listOf("cap", "future")) {
            val row = h.md.annotationSync().syncRow(h.account, wires[name]!!)!!
            assertNull(row.pendingKind)
            assertNull("deferred is not rejected ($name)", row.rejectedFingerprint)
            assertEquals(h.clock + MdAnnotationTestHarness.DAY_MS, row.retryNotBefore)
        }
        for (name in listOf("work", "edition")) {
            val row = h.md.annotationSync().syncRow(h.account, wires[name]!!)!!
            assertNull(row.pendingKind)
            assertNull("stale name is not rejected ($name)", row.rejectedFingerprint)
            assertEquals(0L, row.retryNotBefore)
        }
        for (name in listOf("body", "weird")) {
            val row = h.md.annotationSync().syncRow(h.account, wires[name]!!)!!
            assertNull(row.pendingKind)
            assertEquals("permanent refusal keeps the fingerprint ($name)", fingerprints[wires[name]!!], row.rejectedFingerprint)
        }
        assertNull(
            "unknown work drops the alias for the position pass to rename",
            h.library.workIdentityDao().alias(MdShelfBridge.urlFor("b1"), h.account),
        )
        assertEquals("all marks stay local", 6, h.md.notes().list("b1").size)
    }

    @Test
    fun `an old upload repaired for sync pushes its marks once under the original work`() = runBlocking {
        h.seedCursor()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "repair-annotation-${System.nanoTime()}").apply { mkdirs() }
        val src = File(root, "src").apply { mkdirs() }
        File(src, "SUMMARY.md").writeText("- [One](chapters/01.md)\n- [Two](chapters/02.md)\n")
        File(src, "chapters").mkdirs()
        File(src, "chapters/01.md").writeText("# One\n\nOne body.\n")
        File(src, "chapters/02.md").writeText("# Two\n\nTwo body.\n")
        val old = h.md.books().get("b1")!!.copy(rootPath = root.absolutePath, sourceFingerprint = "fp-old")
        h.md.books().upsert(old)
        val exporter = MdBundleExporter(
            File(root, "bundles").apply { mkdirs() }, h.md.books(), h.md.chapters(), h.md.assets(),
        )
        val probe = File(root, "probe.zip")
        val snapshot = exporter.writeUploadSnapshot(old, probe) as MdBundleExporter.Result.Ok
        val digest = snapshot.output.sha256
        val shelfUrl = MdShelfBridge.urlFor("b1")

        // The old upload has a catalog link and a work binding, but no digest yet.
        h.library.workIdentityDao().forgetFingerprints(listOf(shelfUrl))
        h.library.workIdentityDao().upsert(
            WorkAlias(
                bookUrl = shelfUrl,
                peerId = h.account,
                workId = h.work,
                confidence = WorkAlias.HIGH,
                editionSha = digest,
                resolvedAt = 1,
            ),
        )
        h.library.bookDao().upsert(
            h.library.bookDao().getByUrl(shelfUrl)!!.copy(remoteUuid = "catalog-1"),
        )
        h.queue.addLast(
            h.json(
                JSONObject()
                    .put("book_id", "catalog-1")
                    .put("status", "active")
                    .put("media_type", MdBundle.MEDIA_TYPE)
                    .put("sha256", digest)
                    .put("size_bytes", snapshot.output.bytes)
                    .toString(),
            ),
        )
        val gate = AccountWriteGate()
        val failure = MdBundleFingerprintRepair(
            md = h.md,
            library = h.library,
            importer = MdImporter(context, h.library.bookDao(), h.md),
            exporter = exporter,
            cacheDir = File(root, "cache").apply { mkdirs() },
            http = LiseurSyncHttp(),
            gate = gate,
        ).repair(h.baseUrl(), RemoteCredentials.Anonymous, h.account, null, gate.epoch())
        assertNull(failure)
        assertEquals(digest, h.library.workIdentityDao().fingerprint(shelfUrl)!!.sha256)

        h.repo().saveHighlight("b1", "c1", "One", "the passage", "YELLOW", "r:1:2")
        h.pushResponder = h.autoApplied(rev = 1)
        val first = h.sync()
        assertEquals(1, first.pushed)
        val bodies = h.pushBodies()
        assertEquals(1, bodies.size)
        val pushed = JSONObject(bodies.single()).getJSONArray("annotations").getJSONObject(0)
        assertEquals(h.work, pushed.getString("work_id"))
        assertEquals(digest, pushed.getString("edition_sha"))
        assertEquals("chapters/01.md", pushed.getJSONObject("locator").getString("path"))
        assertEquals("r:1:2", pushed.getJSONObject("locator").getString("anchor"))
        val row = h.md.annotationSync().syncFor(h.account).single()
        assertEquals(h.work, row.workId)
        assertEquals("b1", row.bookId)

        h.sync()
        assertEquals("the mark is pushed only once", 1, h.pushBodies().size)
        assertEquals("the mark is not duplicated locally", 1, h.md.notes().list("b1").size)
        assertEquals(h.work, h.library.workIdentityDao().alias(shelfUrl, h.account)!!.workId)
    }
}
