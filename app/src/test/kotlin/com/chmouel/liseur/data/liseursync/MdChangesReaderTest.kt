package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.markdown.MdSyncEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reading the account feed.
 *
 * The feed is account-wide and holds every surface's positions, so this has to
 * be exact about what it keeps and never fail a page over one row: a malformed
 * op that wedged the cursor would stop a book from ever syncing again.
 */
class MdChangesReaderTest {

    private fun op(extra: Map<String, Any?> = emptyMap(), drop: List<String> = emptyList()): JSONObject =
        JSONObject().apply {
            put("seq", 12)
            put("op_id", "op-12")
            put("work_id", "work-a")
            put("client_ts", "2026-12-14T00:00:00Z")
            put("progression", 0.25)
            extra.forEach { (key, value) -> if (value != null) put(key, value) }
            drop.forEach { remove(it) }
        }

    private fun page(ops: List<JSONObject>, highWater: Any? = 20, hasMore: Boolean = false): JSONObject =
        JSONObject().apply {
            put("ops", org.json.JSONArray(ops))
            if (highWater != null) put("high_water", highWater)
            put("has_more", hasMore)
        }

    @Test
    fun `a page carries its ops and where to resume`() {
        val parsed = MdChangesReader.page(page(listOf(op(), op(mapOf("seq" to 13)))))

        assertNotNull(parsed)
        assertEquals(2, parsed!!.ops.size)
        assertEquals(20L, parsed.highWater)
        assertFalse(parsed.hasMore)
        assertEquals(12L, parsed.ops[0].seq)
        assertEquals("work-a", parsed.ops[0].workId)
    }

    @Test
    fun `a page with more behind it advances to its own last sequence`() {
        val parsed = MdChangesReader.page(
            page(listOf(op(), op(mapOf("seq" to 13))), highWater = 400, hasMore = true),
        )!!

        // `high_water` is the end of the whole feed, not the end of this page:
        // jumping there would skip every op still queued behind this one.
        assertEquals(400L, parsed.highWater)
        assertEquals(13L, parsed.advanceTo)
        assertTrue(parsed.continues)
    }

    @Test
    fun `a has_more page with nothing advanceable is a stall`() {
        val broken = op(drop = listOf("work_id", "seq"))
        val parsed = MdChangesReader.page(page(listOf(broken), highWater = 20, hasMore = true))!!

        assertNull(parsed.advanceTo)
        assertFalse(parsed.continues)
    }

    @Test
    fun `a malformed op still names where the page ends`() {
        val broken = op(drop = listOf("work_id"), extra = emptyMap())
        val noSeq = JSONObject().put("work_id", "work-a")
        val parsed = MdChangesReader.page(
            page(listOf(broken, noSeq, op(mapOf("seq" to 15))), hasMore = true),
        )!!

        assertEquals(1, parsed.ops.size)
        assertEquals(15L, parsed.advanceTo)
    }

    @Test
    fun `a page without a high-water mark is not a page`() {
        // Without it there is nowhere to move the cursor, and guessing would
        // either skip ops or re-read the account for ever.
        assertNull(MdChangesReader.page(page(listOf(op()), highWater = null)))
    }

    @Test
    fun `an op missing its identity is skipped, not fatal`() {
        val broken = op(drop = listOf("work_id"))
        val parsed = MdChangesReader.page(page(listOf(broken, op(mapOf("seq" to 13)))))

        assertNotNull(parsed)
        assertEquals(1, parsed!!.ops.size)
        assertEquals(13L, parsed.ops.single().seq)
    }

    @Test
    fun `a markdown locator is read`() {
        val parsed = MdChangesReader.op(
            op(mapOf("locator" to JSONObject("""{"type":"md","v":1,"path":"a.md","anchor":"b:1:0.5"}"""))),
        )!!

        assertFalse(parsed.unsupportedLocator)
        assertEquals("a.md", parsed.locator?.path)
        assertEquals("b:1:0.5", parsed.locator?.anchor)
    }

    @Test
    fun `a locator sent as a string is read too`() {
        val parsed = MdChangesReader.op(
            op(mapOf("locator" to """{"type":"md","v":1,"path":"a.md"}""")),
        )!!

        assertEquals("a.md", parsed.locator?.path)
    }

    @Test
    fun `a position with no locator is an ordinary position`() {
        // A client whose locator did not fit under the server's limit is told
        // to send the progression alone, so this is a normal op, not a broken
        // one.
        val parsed = MdChangesReader.op(op())!!

        assertNull(parsed.locator)
        assertFalse(parsed.unsupportedLocator)
    }

    @Test
    fun `a locator this build cannot read is marked, not dropped`() {
        val parsed = MdChangesReader.op(
            op(mapOf("locator" to JSONObject("""{"type":"md","v":7,"path":"a.md"}"""))),
        )!!

        assertNull(parsed.locator)
        assertTrue(parsed.unsupportedLocator)
        // The payload is kept whole, so a newer build can still read it.
        assertTrue(parsed.payload.contains("\"v\":7"))
    }

    @Test
    fun `a readium locator is not mistaken for a markdown one`() {
        val parsed = MdChangesReader.op(
            op(mapOf("locator" to JSONObject("""{"href":"/x.epub","type":"application/epub+zip"}"""))),
        )!!

        assertNull(parsed.locator)
        assertTrue(parsed.unsupportedLocator)
    }

    @Test
    fun `a status act is told apart from a move`() {
        val parsed = MdChangesReader.op(
            op(mapOf("kind" to "status", "reading_status" to "paused")),
        )!!

        assertTrue(parsed.isStatus)
        assertEquals(MdSyncEvent.KIND_STATUS, parsed.kind)
        assertEquals(MdSyncEvent.KIND_POSITION, MdChangesReader.op(op())!!.kind)
    }

    @Test
    fun `a resync is recognised by its status or its body`() {
        assertTrue(MdChangesReader.needsResync(410, null))
        assertTrue(MdChangesReader.needsResync(400, """{"error":"resync_required"}"""))
        assertFalse(MdChangesReader.needsResync(200, """{"ops":[]}"""))
        assertFalse(MdChangesReader.needsResync(500, null))
    }

    @Test
    fun `a snapshot sequence is where a resync starts`() {
        assertEquals(40L, MdChangesReader.snapshotSeq(JSONObject().put("snapshot_seq", 40)))
        assertNull(MdChangesReader.snapshotSeq(JSONObject().put("ops", org.json.JSONArray())))
    }
}
