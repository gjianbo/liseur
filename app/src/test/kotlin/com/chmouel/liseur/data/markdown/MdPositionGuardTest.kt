package com.chmouel.liseur.data.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reader's first settle is not a page turn, and a place that arrived from
 * another device is restored, never overwritten by the page reporting it back.
 */
class MdPositionGuardTest {

    private fun remote(anchor: String, updatedAt: Long = 2_000) = MdProgress(
        bookId = "b1",
        chapterId = "c2",
        anchor = anchor,
        updatedAt = updatedAt,
        origin = MdProgress.ORIGIN_REMOTE,
        chapterFraction = 0.4,
    )

    private fun local(anchor: String, updatedAt: Long = 1_000) = MdProgress(
        bookId = "b1",
        chapterId = "c1",
        anchor = anchor,
        updatedAt = updatedAt,
        origin = MdProgress.ORIGIN_PAGE_TURN,
        chapterFraction = 0.1,
    )

    @Test
    fun `a fresh book settles on its default place without storing it`() {
        val guard = MdPositionGuard()
        guard.opened(null)

        assertEquals(MdPositionGuard.Report.SETTLED_DEFAULT, guard.onReport("c1", "b:0:0.000000"))
        assertEquals(MdPositionGuard.Report.SAME_PLACE, guard.onReport("c1", "b:0:0.000000"))
        assertEquals(MdPositionGuard.Report.RECORD, guard.onReport("c1", "b:1:0.100000"))
    }

    @Test
    fun `a stored local place settles without a write and then turns normally`() {
        val guard = MdPositionGuard()
        guard.opened(local("b:1:0.5"))

        assertEquals(MdPositionGuard.Report.SETTLED_RESTORED, guard.onReport("c1", "b:1:0.5"))
        assertEquals(MdPositionGuard.Report.SAME_PLACE, guard.onReport("c1", "b:1:0.5"))
        assertEquals(MdPositionGuard.Report.RECORD, guard.onReport("c1", "b:2:0.25"))
    }

    @Test
    fun `a remote place already stored at open settles without a write`() {
        val guard = MdPositionGuard()
        guard.opened(remote("b:4:0.25"))

        assertEquals(MdPositionGuard.Report.SETTLED_RESTORED, guard.onReport("c2", "b:4:0.25"))
        assertEquals(MdPositionGuard.Report.SAME_PLACE, guard.onReport("c2", "b:4:0.25"))
    }

    @Test
    fun `a remote place arriving after the default settle drives a restore`() {
        val guard = MdPositionGuard()
        guard.opened(null)
        assertEquals(MdPositionGuard.Report.SETTLED_DEFAULT, guard.onReport("c1", "b:0:0.000000"))

        assertTrue(guard.onStored(remote("b:4:0.25"), alreadyHere = false))
        assertEquals(MdPositionGuard.Report.SETTLED_RESTORED, guard.onReport("c2", "b:4:0.25"))
        assertEquals(MdPositionGuard.Report.SAME_PLACE, guard.onReport("c2", "b:4:0.25"))
        assertEquals(MdPositionGuard.Report.RECORD, guard.onReport("c2", "b:5:0.1"))
    }

    @Test
    fun `the same remote revision replayed is not a new restore`() {
        val guard = MdPositionGuard()
        guard.opened(null)
        guard.onReport("c1", "b:0:0.000000")

        assertTrue(guard.onStored(remote("b:4:0.25"), alreadyHere = false))
        assertFalse(guard.onStored(remote("b:4:0.25"), alreadyHere = false))
    }

    @Test
    fun `a local update is not treated as a remote restore`() {
        val guard = MdPositionGuard()
        guard.opened(null)
        guard.onReport("c1", "b:0:0.000000")

        assertFalse(guard.onStored(local("b:1:0.5"), alreadyHere = false))
        assertEquals(MdPositionGuard.Report.RECORD, guard.onReport("c1", "b:1:0.5"))
    }

    @Test
    fun `a remote place already on screen does not ask for a jump or swallow a page turn`() {
        val guard = MdPositionGuard()
        guard.opened(null)
        guard.onReport("c1", "b:0:0.000000")

        assertFalse(guard.onStored(local("b:0:0.000000").copy(origin = MdProgress.ORIGIN_REMOTE), alreadyHere = true))
        assertEquals(MdPositionGuard.Report.SAME_PLACE, guard.onReport("c1", "b:0:0.000000"))
        assertEquals(MdPositionGuard.Report.RECORD, guard.onReport("c1", "b:1:0.1"))
    }

    @Test
    fun `a reader-chosen chapter or jump is stored as a move`() {
        val guard = MdPositionGuard()
        guard.opened(remote("b:4:0.25"))
        guard.onReport("c2", "b:4:0.25")

        guard.readerMoved()
        assertEquals(MdPositionGuard.Report.RECORD, guard.onReport("c3", "b:0:0.000000"))
        guard.readerMoved()
        assertEquals(MdPositionGuard.Report.RECORD, guard.onReport("c3", "b:0:0.000000"))
    }
}
