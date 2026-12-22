package com.chmouel.liseur.data.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wire ids are protocol identities: deterministic from one device's key and a
 * local record key, different across devices for the same passage, and safe to
 * put in a URL path.
 */
class MdWireIdTest {

    @Test
    fun `the same device and local key always derive the same wire id`() {
        val first = MdWireId.forNote("device-a", "n_0123456789abcdef")
        val second = MdWireId.forNote("device-a", "n_0123456789abcdef")

        assertEquals(first, second)
        assertTrue(first, first.startsWith("md1-"))
        assertEquals(36, first.length)
        assertTrue(first.drop(4).all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `two devices marking the same local key get different wire ids`() {
        val a = MdWireId.forNote("device-a", "n_0123456789abcdef")
        val b = MdWireId.forNote("device-b", "n_0123456789abcdef")

        assertNotEquals(a, b)
    }

    @Test
    fun `a bookmark's local key is its place and differs from a note's`() {
        val bookmark = MdWireId.forBookmark("device-a", "b1", "c1", "b:2:0.5")
        val again = MdWireId.forLocalKey("device-a", "bookmark\u0000b1\u0000c1\u0000b:2:0.5")
        val otherAnchor = MdWireId.forBookmark("device-a", "b1", "c1", "b:2:0.6")
        val otherDevice = MdWireId.forBookmark("device-b", "b1", "c1", "b:2:0.5")
        val note = MdWireId.forNote("device-a", "b_0123456789abcdef")

        assertEquals(bookmark, again)
        assertNotEquals(bookmark, otherAnchor)
        assertNotEquals(bookmark, otherDevice)
        assertNotEquals(bookmark, note)
    }

    @Test
    fun `the wire id is at most 64 bytes and free of control characters`() {
        val id = MdWireId.forNote("设备-α", "n_中文")
        assertTrue(MdWireId.usable(id))
        assertTrue(id.toByteArray(Charsets.UTF_8).size <= 64)
        assertTrue(id.all { it.code in 0x21..0x7E })
    }

    @Test
    fun `usable accepts opaque remote ids and rejects empty, controls and overlong`() {
        assertTrue(MdWireId.usable("legacy.id/with-dots"))
        assertTrue(MdWireId.usable("a".repeat(64)))
        assertFalse(MdWireId.usable(""))
        assertFalse(MdWireId.usable("a".repeat(65)))
        assertFalse(MdWireId.usable("bad\u0000id"))
        assertFalse(MdWireId.usable("bad\nid"))
        assertFalse(MdWireId.usable("bad\u007Fid"))
        assertFalse(MdWireId.usable("bad\u0085id"))
    }

    @Test
    fun `isWireId recognises minted ids only`() {
        assertTrue(MdWireId.isWireId(MdWireId.forNote("device-a", "n1")))
        assertFalse(MdWireId.isWireId("n_0123456789abcdef"))
        assertFalse(MdWireId.isWireId("b_0123456789abcdef"))
        assertFalse(MdWireId.isWireId("md1-"))
        assertFalse(MdWireId.isWireId("md1-" + "a".repeat(61)))
    }
}
